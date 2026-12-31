package trip.application.agent;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import trip.BizException;
import trip.application.agent.ModelGateway.Response;
import trip.application.agent.ModelGateway.Usage;
import trip.application.config.AgentLoopProperties;
import trip.application.config.AgentSettings;
import trip.application.port.ModelOptions;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * 意图识别、历史摘要和规划共用的模型调用入口。每次调用显式传入本轮额度。
 */
@Component
public class ModelInvoker {
    private static final Logger TIMING = LoggerFactory.getLogger("trip.timing");

    public enum Stage { INTENT, PLANNING, MEMORY }

    @Resource
    private ModelOptions options;

    /**
     * 模型网关负责单次协议交换，重试与执行时限由这里统一控制。
     */
    @Resource
    private ModelGateway model;

    /**
     * 与工具和 HTTP 请求使用不同的线程池，等待调度的时间也计入本轮时限。
     */
    @Resource(name = "agentModelExecutor")
    private ExecutorService modelExecutor;

    /**
     * 单次请求的上下文窗口和本地 Token 估算器。
     */
    @Resource
    private ContextBudgetManager estimator;

    /**
     * 提供请求估算参数、重试次数、退避间隔和重试前需预留的时间。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 每次重试都重新申请额度，沿用同一份请求和整轮截止时间。
     */
    public AiMessage invoke(ChatRequest request, ExecutionBudget budget) throws Exception {
        return invoke(request, budget, Stage.PLANNING);
    }

    public AiMessage invoke(ChatRequest request, ExecutionBudget budget, Stage stage) throws Exception {
        int prompt = estimator.estimateRequest(request, settings);
        int requested = request.maxOutputTokens() == null ? estimator.getOutput() : request.maxOutputTokens();
        if (stage == Stage.PLANNING) requested = options.limit(options.getPlanningOutput(), requested);
        for (int attempt = 0; ; attempt++) {
            int allowance = budget.reserveModelCall(prompt, requested);
            ChatRequest allocated = withOutputLimit(request, allowance);
            try {
                Response response = exchange(allocated, budget, stage, attempt);
                recordResponse(budget, response, prompt);
                return response.getMessage();
            } catch (BizException failure) {
                recordFailure(budget, failure, prompt, allowance, requested);
                if (!canRetry(failure, attempt, budget)) throw failure;
                Thread.sleep(settings.getLoop().getRetryDelay());
            }
        }
    }

    /**
     * 仅收紧生成上限，保留原有消息、响应格式和可用工具。
     */
    private ChatRequest withOutputLimit(ChatRequest request, int allowance) {
        if (Objects.equals(request.maxOutputTokens(), allowance)) return request;
        ChatRequest.Builder builder = ChatRequest.builder().modelName(request.modelName())
                .messages(request.messages()).maxOutputTokens(allowance);
        if (request.responseFormat() != null) builder.responseFormat(request.responseFormat());
        if (request.toolSpecifications() != null) builder.toolSpecifications(request.toolSpecifications());
        return builder.build();
    }

    /**
     * 提交和等待分别检查剩余时间。超时、取消或调用方中断时终止未完成的任务。
     */
    private Response exchange(ChatRequest request, ExecutionBudget budget, Stage stage, int attempt) throws Exception {
        Attempt timing = new Attempt();
        Future<Response> task = null;
        Response reply = null;
        try {
            task = submit(request, budget.getRemainingMillis(), timing);
            reply = task.get(budget.getRemainingMillis(), TimeUnit.MILLISECONDS);
            return reply;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception) throw (Exception) ex.getCause();
            if (ex.getCause() instanceof Error) throw (Error) ex.getCause();
            throw new IllegalStateException(ex.getCause());
        } catch (TimeoutException ex) {
            throw ExecutionBudget.exhausted("执行时间");
        } finally {
            if (task != null) task.cancel(true);
            timing.log(budget, stage, attempt, request, reply);
        }
    }

    /**
     * 将单次网关调用交给模型线程池，线程池拒绝调度时按瞬时失败处理。
     */
    private Future<Response> submit(ChatRequest request, long timeoutMillis, Attempt timing) {
        try {
            /*
             * 原始模型输出只返回给调用方，经过业务验收后再由执行图推送给用户。
             */
            return modelExecutor.submit(() -> {
                timing.queueMillis = timing.elapsed();
                return model.exchange(request, ignored -> {}, timeoutMillis);
            });
        } catch (RejectedExecutionException ex) {
            throw new BizException(503, "模型请求繁忙，请稍后重试。", BizException.Kind.TRANSIENT);
        }
    }

    /**
     * 每次真实尝试独立计时，超时或失败同样留痕。只记录工具名和用量，不记录指令、参数和正文。
     */
    private static final class Attempt {
        private final long start = System.nanoTime();
        private volatile Long queueMillis;

        long elapsed() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }

        void log(ExecutionBudget budget, Stage stage, int retry, ChatRequest request, Response reply) {
            if (!TIMING.isDebugEnabled()) return;
            long total = elapsed();
            Usage usage = reply == null ? null : reply.getUsage();
            String tools = reply == null ? "" : reply.getMessage().toolExecutionRequests().stream()
                    .map(call -> call.name()).collect(Collectors.joining(","));
            TIMING.debug("model turn={} call={} stage={} model={} retry={} ok={} queueMs={} firstTokenMs={} "
                            + "totalMs={} input={} output={} reasoning={} tools={}",
                    budget.getTurnId(), budget.getRequests(), stage, request.modelName(), retry, reply != null,
                    queueMillis, reply == null ? null : reply.getFirstTokenMillis(), total,
                    usage == null ? null : usage.getInputTokens(), usage == null ? null : usage.getOutputTokens(),
                    usage == null ? null : usage.getReasoningTokens(), tools);
        }
    }

    /**
     * 优先使用供应商的实际用量，缺少 usage 时再做本地估算。
     */
    private void recordResponse(ExecutionBudget budget, Response response, int prompt) {
        Usage usage = response.getUsage();
        if (usage != null) {
            budget.recordTokens(usage.getInputTokens(), usage.getOutputTokens());
        } else {
            budget.recordTokens(prompt, estimator.estimateTokenCountInMessage(response.getMessage()));
        }
    }

    /**
     * 失败时按估算输入记账，截断时计入本次全部输出额度。
     */
    private void recordFailure(ExecutionBudget budget, BizException failure, int prompt, int allowance, int requested) {
        boolean truncated = failure.getKind() == BizException.Kind.OUTPUT_LIMIT;
        budget.recordTokens(prompt, truncated ? allowance : 0);
        if (truncated && allowance < requested) throw ExecutionBudget.exhausted("剩余输出额度");
    }

    /**
     * 仅重试瞬时失败，且退避后仍须留有执行时间。认证失败、限流和部分响应不重放。
     */
    private boolean canRetry(BizException failure, int attempt, ExecutionBudget budget) {
        AgentLoopProperties loop = settings.getLoop();
        if (failure.getKind() != BizException.Kind.TRANSIENT || attempt >= loop.getModelRetries()) return false;
        return budget.getRemainingMillis() >= (long) loop.getRetryDelay() + loop.getRetryReserve();
    }
}
