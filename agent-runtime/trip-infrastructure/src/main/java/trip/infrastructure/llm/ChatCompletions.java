package trip.infrastructure.llm;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.ModelGateway;
import trip.application.config.AgentSettings;
import trip.application.model.ChatPayload;
import trip.application.port.ModelOptions;
import trip.client.dto.AgentEvent;
import trip.client.dto.CompletionChunk.CallDelta;
import trip.client.dto.CompletionChunk.Choice;
import trip.client.dto.CompletionChunk.FunctionDelta;
import trip.client.dto.CompletionChunk.Part;
import trip.client.dto.CompletionChunk;
import trip.client.dto.CompletionRequest;
import trip.client.json.ChatJson;
import trip.client.json.Json;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 负责一次模型 HTTP 交互，将 LangChain4j 请求转换成供应商协议，再从响应中还原文本或工具请求。
 * {@link trip.application.agent.ModelInvoker} 控制调度和重试，{@link ResponseAssembler} 负责拼接响应。
 */
@Component("modelGateway")
public class ChatCompletions implements ModelGateway {
    /**
     * 当前模型地址、模型名和服务端凭据。
     */
    @Resource
    private ModelConfig config;

    /**
     * 模型连接和读取超时的来源，实际等待还受本轮剩余时间限制。
     */
    @Resource
    private ModelOptions options;

    /**
     * 组装请求时按模型配置选择生成选项，与应用层的请求估算保持一致。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 建立连接的超时上限，单位为毫秒。
     */
    private int connectMs;

    /**
     * 单次阻塞读取的超时上限，整轮截止时间由调用方另外控制。
     */
    private int readMs;

    /**
     * 启动时将配置时长转换为连接 API 使用的毫秒数，拒绝会导致无限等待的零值。
     */
    @PostConstruct
    void initialize() {
        connectMs = Math.toIntExact(options.getConnectTimeout().toMillis());
        readMs = Math.toIntExact(options.getReadTimeout().toMillis());
        if (connectMs < 1 || readMs < 1) throw new BizException("模型超时必须是正的毫秒数。");
    }

    @Override
    public AiMessage complete(ChatRequest request, Consumer<AgentEvent> emit) throws Exception {
        return exchange(request, emit, Long.MAX_VALUE).getMessage();
    }

    /**
     * 将请求序列化并发送一次，按 HTTP 状态和响应格式处理结果。
     * 模型返回的工具调用只在这里组装，实际执行要等应用层校验授权和额度。
     */
    @Override
    public Response exchange(ChatRequest request, Consumer<AgentEvent> emit, long timeoutMillis) throws Exception {
        long started = System.nanoTime();
        String model = request.modelName() == null ? config.getModel() : request.modelName();
        CompletionRequest body = ChatPayload.request(model, request, settings);
        HttpURLConnection connection = openConnection(timeoutMillis);
        byte[] payload = Json.stringify(body).getBytes(UTF_8);
        connection.setFixedLengthStreamingMode(payload.length);
        try {
            send(connection, payload);
            int status = connection.getResponseCode();
            if (status != 200) throw httpFailure(status);
            return readResponse(connection, emit, started);
        } catch (java.net.ConnectException | java.net.UnknownHostException ex) {
            throw new BizException(502, "模型连接失败，请检查模型地址或网络。", BizException.Kind.TRANSIENT);
        } catch (IllegalArgumentException ex) {
            throw new BizException(502, "模型响应格式错误，请重新发送。", BizException.Kind.PROTOCOL);
        } catch (IOException ex) {
            throw new BizException(502, "模型连接或响应异常，本轮未保存。请检查模型配置和网络。");
        } finally {
            connection.disconnect();
        }
    }

    /**
     * 用本轮剩余时间收紧连接和读取时限，关闭自动重定向，避免将授权请求转发到其他地址。
     */
    private HttpURLConnection openConnection(long timeoutMillis) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) config.getEndpoint().toURL().openConnection(Proxy.NO_PROXY);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout((int) Math.min(connectMs, timeoutMillis));
        connection.setReadTimeout((int) Math.min(readMs, timeoutMillis));
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Authorization", "Bearer " + config.getKey());
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "text/event-stream, application/json");
        connection.setDoOutput(true);
        return connection;
    }

    private void send(HttpURLConnection connection, byte[] payload) throws IOException {
        try (OutputStream out = connection.getOutputStream()) {
            out.write(payload);
        }
    }

    /**
     * 把供应商状态码转换成应用层错误类别，让调用方区分配置问题、限流和可重试的瞬时故障。
     */
    private BizException httpFailure(int status) {
        String prefix = "模型服务 HTTP " + status + "，";
        switch (status) {
            case 401:
            case 403:
                return new BizException(502, prefix + "请检查密钥和模型权限。", BizException.Kind.CONFIGURATION);
            case 404:
                return new BizException(502, prefix + "请检查模型地址和模型名称。", BizException.Kind.CONFIGURATION);
            case 429:
                return new BizException(502, prefix + "已达到调用限额。", BizException.Kind.RATE_LIMIT);
            default:
                BizException.Kind kind = transientStatus(status) ? BizException.Kind.TRANSIENT : BizException.Kind.PROTOCOL;
                return new BizException(502, prefix + "请稍后重试。", kind);
        }
    }

    private boolean transientStatus(int status) {
        return status == 408 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    /**
     * 根据响应类型选择完整 JSON 或 SSE 解析路径，兼容未按流式请求返回分片的网关。
     */
    private Response readResponse(HttpURLConnection connection, Consumer<AgentEvent> emit, long started)
            throws IOException, InterruptedException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(connection.getInputStream(), UTF_8))) {
            String type = connection.getContentType();
            boolean json = type != null && type.split(";", 2)[0].strip().equalsIgnoreCase("application/json");
            return read(in, json, emit, started);
        }
    }

    /**
     * 两种响应共用同一个组装器，在返回前统一检查是否正常结束且内容完整。
     */
    private static Response read(BufferedReader in, boolean json, Consumer<AgentEvent> emit, long started)
            throws IOException, InterruptedException {
        ResponseAssembler response = new ResponseAssembler(json, emit, started);
        if (json) {
            /*
             * 兼容网关可能返回包含换行的完整 JSON。
             */
            response.accept(ChatJson.read(in));
        } else {
            response.readEvents(in);
        }
        return response.complete();
    }

    /**
     * 每次请求独占。收到结束原因后仍接收后续的用量分片，直到 [DONE] 或流结束。
     */
    private static final class ResponseAssembler {
        /**
         * 完整响应读取 message，流式响应逐片读取 delta。
         */
        private final boolean json;

        /**
         * 模型接口的文本事件接收器。规划时 ModelInvoker 忽略原始分片，由执行图另行交付验收后的答复。
         */
        private final Consumer<AgentEvent> emit;

        /**
         * 暂存普通文本，首次收到工具调用时清空。
         */
        private final StringBuilder text = new StringBuilder();

        /**
         * 按调用索引分别累积参数，允许多个函数的分片交错到达，最终按索引排序。
         */
        private final Map<Integer,CallFragments> calls = new TreeMap<>();

        /**
         * 最近一次收到的用量统计，可能在正文结束之后单独返回。
         */
        private Usage usage;

        /**
         * 完整 JSON 默认已结束，流式响应需收到正常结束原因或结束标记。
         */
        private boolean finished;

        private final long started;
        private Long firstTokenMillis;

        private ResponseAssembler(boolean json, Consumer<AgentEvent> emit, long started) {
            this.started = started;
            this.json = json;
            this.finished = json;
            this.emit = emit;
        }

        /**
         * 逐行处理 SSE 数据，识别错误事件和结束标记。中断后停止继续组装。
         */
        private void readEvents(BufferedReader in)
                throws IOException, InterruptedException {
            String line;
            while ((line = in.readLine()) != null) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (line.startsWith("event:") && line.substring(6).strip().equals("error"))
                    throw new BizException(502, "模型返回错误，请重试。");
                if (!line.startsWith("data:")) continue;
                String value = line.substring(5).strip();
                if ("[DONE]".equals(value)) {
                    finished = true;
                    return;
                }
                accept(ChatJson.read(value));
            }
        }

        /**
         * 先记录用量，再处理首个候选的结束原因、工具增量和文本。只带用量的分片无需正文。
         */
        private void accept(CompletionChunk packet) throws InterruptedException {
            if (Thread.interrupted()) throw new InterruptedException();
            validatePacket(packet);
            recordUsage(packet.getUsage());
            Choice choice = packet.getChoices().isEmpty() ? null : packet.getChoices().get(0);
            if (choice == null) return;

            acceptFinishReason(choice.getFinishReason());
            Part part = json ? choice.getMessage() : choice.getDelta();
            if (part == null) return;
            if (firstTokenMillis == null && (!part.getToolCalls().isEmpty()
                    || part.getContent() != null && !part.getContent().isEmpty())) {
                firstTokenMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            }
            appendCalls(part);
            appendText(part.getContent());
        }

        private void validatePacket(CompletionChunk packet) {
            if (packet == null || Boolean.TRUE.equals(packet.getError()) || packet.getChoices() == null)
                throw new BizException(502, "模型返回错误，请重试。");
        }

        private void recordUsage(CompletionChunk.Usage counts) {
            if (counts != null) usage = new Usage(counts.getPromptTokens(), counts.getCompletionTokens(), counts.getReasoningTokens());
        }

        /**
         * 区分正常文本、工具调用、输出截断和输入超窗，截断内容不能当成完整动作执行。
         */
        private void acceptFinishReason(String reason) {
            switch (reason == null ? "" : reason) {
                case "": return;
                case "stop":
                case "tool_calls":
                    finished = true;
                    return;
                case "length":
                    throw new BizException(502, "模型回复达到输出上限，请缩小本轮范围。", BizException.Kind.OUTPUT_LIMIT);
                case "model_context_window_exceeded":
                    throw new BizException(502, "输入超出模型窗口，请缩小上下文。", BizException.Kind.INPUT_LIMIT);
                default:
                    throw new BizException(502, "模型回复异常结束，本轮未保存。请重试。", BizException.Kind.PROTOCOL);
            }
        }

        /**
         * 首次出现工具调用时撤回先前文本。优先按分片索引归组，未提供索引时使用数组位置。
         */
        private void appendCalls(Part part) {
            for (int position = 0; position < part.getToolCalls().size(); position++) {
                if (calls.isEmpty() && !text.isEmpty()) {
                    text.setLength(0);
                    emit.accept(AgentEvent.clear());
                }
                CallDelta call = part.getToolCalls().get(position);
                int index = call == null || call.getIndex() == null ? position : call.getIndex();
                calls.computeIfAbsent(index, i -> new CallFragments()).append(call);
            }
        }

        /**
         * 仅在尚未出现工具请求时累计文本并通知调用方。
         */
        private void appendText(String delta) {
            if (!calls.isEmpty() || delta == null || delta.isEmpty()) return;
            text.append(delta);
            emit.accept(AgentEvent.delta(delta));
        }

        /**
         * 确认响应完整后，按是否存在工具调用构造对应的模型消息，并附上本次实际用量。
         */
        private Response complete() {
            if (!finished || calls.isEmpty() && text.toString().isBlank())
                throw new BizException(502, "模型没有给出完整回复，请重试。");
            AiMessage message = calls.isEmpty() ? AiMessage.from(text.toString())
                    : AiMessage.from(calls.values().stream().map(CallFragments::complete).toList());
            return new Response(message, usage, firstTokenMillis);
        }
    }

    /**
     * GLM / OpenAI 兼容接口可能交错返回多个函数的参数片段。
     */
    private static final class CallFragments {
        private String id;
        private String name;

        /**
         * 同一函数的参数字符串可能分散在多个分片中，拼接完成后再交给工具层解析。
         */
        private final StringBuilder arguments = new StringBuilder();

        /**
         * 保留分片中最近出现的非空编号和函数名，将参数片段依次追加。
         */
        void append(CallDelta part) {
            if (part == null) return;
            if (part.getId() != null && !part.getId().isEmpty()) id = part.getId();
            FunctionDelta function = part.getFunction();
            if (function == null) return;
            if (function.getName() != null && !function.getName().isEmpty()) name = function.getName();
            if (function.getArguments() != null) arguments.append(function.getArguments());
        }

        /**
         * 核对调用编号和函数名，确保后续工具回执能与这次请求正确配对。
         */
        ToolExecutionRequest complete() {
            if (id == null || id.isBlank() || name == null || name.isBlank()) {
                throw new BizException(502, "模型缺少工具调用标识。", BizException.Kind.PROTOCOL);
            }
            return ToolExecutionRequest.builder().id(id).name(name).arguments(arguments.toString()).build();
        }
    }
}
