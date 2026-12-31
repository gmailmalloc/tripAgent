package trip.adapter.web;

import jakarta.annotation.Resource;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import trip.BizException;
import trip.application.config.AgentSettings;
import trip.application.port.RunRegistry.Recovery;
import trip.application.service.SessionView;
import trip.application.service.TripSessionService.MessageTurn;
import trip.application.service.TripSessionService.PendingCommit;
import trip.application.service.TripSessionService;
import trip.client.dto.SessionRequest;
import trip.client.dto.StreamEvent;
import trip.client.dto.WebResponse.Failure;
import trip.client.dto.WebResponse.Health;
import trip.client.dto.WebResponse.RecoveryStatus;
import trip.client.dto.WebResponse.SessionList;
import trip.client.json.WebJson;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 编译器为三条旧查询入口生成桥接方法，使已编译的 Java 调用方仍可链接。
 */
interface SessionQueries<H, L, R> {
    H health();
    L list() throws SQLException;
    R recovery(String id) throws SQLException;
}

/**
 * Spring MVC 负责路由。会话写操作在解析请求前加锁，断开 SSE 时取消未提交的计算。
 */
@RestController
@RequestMapping("/api")
public class TripController implements SessionQueries<Health, SessionList, RecoveryStatus> {
    /**
     * 当前进程正在写入的会话编号。同一会话一次只处理一个写请求，不同会话可并行。
     */
    private final Set<String> busy = ConcurrentHashMap.newKeySet();

    /**
     * 负责会话版本校验、准备本轮计算及保存结果。
     */
    @Resource
    private TripSessionService sessions;

    /**
     * 随会话列表返回给页面的模型名称。
     */
    @Resource(name = "modelName")
    private String modelName;

    /**
     * 处理整轮对话的工作线程池，HTTP 线程仍持有响应流和最终提交权。
     */
    @Resource(name = "modelWorkers")
    private ExecutorService workers;

    /**
     * 限定请求体大小和等待执行事件时的心跳间隔。
     */
    @Resource
    private AgentSettings settings;

    @Override
    @GetMapping("/health")
    public Health health() { return new Health(true); }

    @Override
    @GetMapping("/sessions")
    public SessionList list() throws SQLException {
        return new SessionList(sessions.summaries(), modelName);
    }

    @PostMapping("/sessions")
    public SessionView create(HttpServletRequest request) throws IOException, SQLException {
        payload(request);
        return sessions.createSession();
    }

    @GetMapping("/sessions/{id}")
    public SessionView get(@PathVariable String id) throws SQLException {
        validateId(id);
        return sessions.session(id);
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, HttpServletRequest request) throws Exception {
        acquire(id);
        try {
            sessions.delete(id, payload(request).requiredVersion());
            return ResponseEntity.noContent().build();
        } finally {
            busy.remove(id);
        }
    }

    /**
     * 接收报价面板提交的明确决定，直接交给会话服务核对报价并审批，绕过模型规划。
     */
    @PostMapping("/sessions/{id}/decision")
    public SessionView decision(@PathVariable String id, HttpServletRequest request) throws Exception {
        acquire(id);
        try {
            SessionRequest body = payload(request);
            return sessions.decide(id, body.requiredVersion(), body.getQuoteId(), body.getApproved());
        } finally {
            busy.remove(id);
        }
    }

    /**
     * 查询当前会话可恢复的任务，返回原始输入和运行编号，供页面选择继续或放弃。
     */
    @Override
    @GetMapping("/sessions/{id}/run")
    public RecoveryStatus recovery(@PathVariable String id) throws SQLException {
        validateId(id);
        Recovery recovery = sessions.recovery(id);
        return recovery == null ? RecoveryStatus.empty()
                : new RecoveryStatus(recovery.getRunId(), recovery.getText(), recovery.getStatus());
    }

    /**
     * 按会话版本和运行编号放弃指定草稿，保留已提交的历史对话。
     */
    @DeleteMapping("/sessions/{id}/run")
    public ResponseEntity<Void> discard(@PathVariable String id, HttpServletRequest request) throws Exception {
        acquire(id);
        try {
            SessionRequest body=payload(request);
            sessions.discard(id,body.requiredVersion(),body.getRunId());
            return ResponseEntity.noContent().build();
        } finally { busy.remove(id); }
    }

    /**
     * 普通对话的 HTTP 入口。先占用会话并校验请求，携带任务编号时还要核对恢复条件。
     * 工作线程通过 {@link MessageTurn#execute} 计算结果，HTTP 线程在 {@link TurnStream#writeResponse} 中提交并返回会话。
     */
    @PostMapping("/sessions/{id}/messages")
    public void messages(@PathVariable String id, HttpServletRequest request, HttpServletResponse response)
            throws IOException, SQLException {
        acquire(id);
        try {
            SessionRequest body = payload(request);
            MessageTurn turn = sessions.prepareMessage(id, body.requiredVersion(), body.getText(), body.getRunId());
            stream(response, turn, Boolean.TRUE.equals(body.getObserve()));
        } finally {
            busy.remove(id);
        }
    }

    private static void validateId(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,128}")) throw new BizException("无效的会话 ID。");
    }

    /**
     * 以原子方式登记写入中的会话，重复写请求立即返回冲突。
     */
    private void acquire(String id) {
        validateId(id);
        if (!busy.add(id)) throw new BizException(409, "对话正在处理，请稍后再试。");
    }

    @ExceptionHandler({BizException.class, SQLException.class})
    public ResponseEntity<Failure> error(Exception e) {
        int status = e instanceof BizException ? ((BizException) e).getStatus() : 500;
        return ResponseEntity.status(status).body(new Failure(safeError(e)));
    }

    /**
     * 先限制内容类型和读取长度，多读一个字节判断是否超限，再解析业务字段。
     */
    private SessionRequest payload(HttpServletRequest request) throws IOException {
        requireJson(request.getContentType());
        byte[] bytes = request.getInputStream().readNBytes(settings.getRequestBytes() + 1);
        if (bytes.length > settings.getRequestBytes()) throw new BizException(413, "请求内容过长。");
        return decodeRequest(bytes);
    }

    private void requireJson(String type) {
        if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/json"))
            throw new BizException(415, "请使用 JSON 请求。");
    }

    private SessionRequest decodeRequest(byte[] bytes) {
        try {
            SessionRequest result = WebJson.readRequest(bytes);
            if (result == null) throw new BizException("请求应为 JSON 对象。");
            return result;
        } catch (IOException e) {
            throw new BizException("请求 JSON 格式或字段类型错误。");
        }
    }

    /**
     * 会话提交成功后发送的完成事件，携带最新版本和各面板所需的数据。
     */
    @Value
    private static class Completed {
        private String type = "done";
        private SessionView session;
    }

    /**
     * HTTP 线程独占连接和提交权。等待模型时发送 SSE 注释，写失败即中断计算并放弃未保存的回合。
     */
    private void stream(HttpServletResponse http, TripSessionService.MessageTurn turn, boolean observe) throws IOException {
        http.setContentType("text/event-stream;charset=UTF-8");
        TurnStream stream = new TurnStream(turn, observe);
        Future<PendingCommit> computation = workers.submit(stream::execute);
        try {
            stream.writeResponse(http.getOutputStream(), computation);
        } catch (IOException disconnected) {
            turn.cancel();
            throw disconnected;
        } finally {
            computation.cancel(true);
        }
    }

    /**
     * 每次请求独占事件队列，结束标记按对象身份识别。
     */
    private final class TurnStream {
        /**
         * 本次请求的工作副本，负责计算、提交前检查以及取消处理。
         */
        private final TripSessionService.MessageTurn turn;

        /**
         * 工作线程写入进度和文本，HTTP 线程依次取出并推送，避免多个线程同时写连接。
         */
        private final LinkedBlockingQueue<StreamEvent> events = new LinkedBlockingQueue<>();

        /**
         * 内部结束标记只表示生产者已停止，计算是否成功还要读取 Future。
         */
        private final StreamEvent end = new StreamEvent("end", null);

        private final boolean observe;

        private TurnStream(TripSessionService.MessageTurn turn, boolean observe) {
            this.observe = observe;
            this.turn = turn;
        }

        /**
         * 工作线程只计算并返回待提交操作。即使抛出异常也要通知 HTTP 线程结束等待。
         */
        private PendingCommit execute() throws Exception {
            try {
                return turn.execute((type, text) -> events.add(new StreamEvent(type, text)),
                        observe ? event -> events.add(new StreamEvent("observation", null, event)) : null);
            } finally {
                events.add(end);
            }
        }

        /**
         * 先发完队列中的事件，再调用 {@link PendingCommit#commit} 保存会话，最后发送 done。
         * 若最后一次写连接失败，已经完成的提交仍然有效。
         */
        private void writeResponse(ServletOutputStream out, Future<PendingCommit> computation) throws IOException {
            try {
                writeEvents(out);
                SessionView response = computation.get().commit();
                send(out, WebJson.event(new Completed(response)));
            } catch (InterruptedException interrupted) {
                turn.cancel();
                Thread.currentThread().interrupt();
            } catch (ExecutionException | SQLException | RuntimeException error) {
                Throwable failure = error instanceof ExecutionException ? error.getCause() : error;
                send(out, WebJson.event(new StreamEvent("error", safeError(failure))));
            }
        }

        /**
         * 在队列空闲时发送 SSE 心跳，及时发现断开的连接。收到内部结束标记后退出。
         */
        private void writeEvents(ServletOutputStream out) throws IOException, InterruptedException {
            while (true) {
                StreamEvent event = events.poll(settings.getHeartbeat(), TimeUnit.SECONDS);
                if (event == end) return;
                if (event == null) {
                    out.write(": ping\n\n".getBytes(UTF_8));
                    out.flush();
                } else {
                    send(out, WebJson.event(event));
                }
            }
        }
    }

    /**
     * 保留业务异常中可展示的说明，数据库和未知错误只返回统一提示。
     */
    private static String safeError(Throwable error) {
        if (error instanceof BizException) return ((BizException) error).getMessage();
        if (error instanceof SQLException) return "本轮未保存，请检查本地数据库后重试。";
        return "本轮未完成，请稍后重试或新建对话。";
    }

    private void send(OutputStream out, byte[] frame) throws IOException {
        out.write(frame);
        out.flush();
    }
}
