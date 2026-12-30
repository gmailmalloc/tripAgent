package trip.application.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import lombok.Value;
import trip.BizException;
import trip.application.agent.AgentContext;
import trip.application.tool.ToolCallGuard.Key;
import trip.application.tool.TripTools.*;
import trip.client.api.ToolContract.Input;
import trip.client.dto.AgentSnapshot.State;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ExecutionStep;
import trip.client.json.Json;
import trip.domain.gateway.TravelGateway;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/**
 * 只注册 TripTools 显式开放的方法。用户确认不在此集合中。
 */
public final class ToolExecutor {
    /**
     * 所有已注册的工具说明，调用前仍需核对本轮授权。
     */
    private static final List<ToolSpecification> TOOLS = ToolBinding.specifications();

    /**
     * 本轮工作副本。只在调用线程按顺序合并查询结果、更新缓存和记录进度。
     */
    private final AgentContext context;

    /**
     * 绑定当前工作副本的工具实例，负责单次调用和会改变候选方案的试算。
     */
    private final TripTools tools;

    /**
     * 并行任务各自创建只读工具实例，共用此查询接口。
     */
    private final TravelGateway suppliers;

    /**
     * 把去重后的只读请求交给工具线程池，按整轮剩余时间等待。
     */
    private final ReadBatch readBatch;

    ToolExecutor(AgentContext context, TravelGateway suppliers, ReadBatch readBatch) {
        this.readBatch = readBatch;
        this.context = context;
        this.suppliers = suppliers;
        this.tools = new TripTools(context, suppliers);
    }

    public static List<ToolSpecification> specifications() { return TOOLS; }

    /**
     * 只有已注册并明确允许合批的工具才能进入并行读路径。
     */
    public static boolean canBatch(ToolExecutionRequest call) {
        ToolBinding<?, ?> binding = ToolBinding.find(call.name());
        return binding != null && binding.getStep().batch();
    }

    public static ToolExecutionResultMessage rejected(ToolExecutionRequest call, String reason) {
        return Outcome.rejected(call, reason).getMessage();
    }

    /**
     * 同一次执行保留业务结果与模型回执。只有回执进入对话历史和持久化检查点。
     */
    @Value
    public static class Outcome<T> {
        /**
         * 发回模型的消息，以原始调用 ID 与请求配对。
         */
        private ToolExecutionResultMessage message;
        private Input input;
        private Key key;

        /**
         * 成功时为业务对象，拒绝时为包含原因的结构化回执。
         */
        private T value;

        private Outcome(ToolExecutionRequest call, Input input, Key key, T value, String observation) {
            this.message = ToolExecutionResultMessage.from(call, observation);
            this.input = input;
            this.key = key;
            this.value = value;
        }

        private static <T> Outcome<T> success(Invocation request, ToolResult<T> result) {
            return new Outcome<>(request.getCall(), request.getInput(), request.getKey(),
                    result.getValue(), result.observation());
        }

        /**
         * 保留原调用 ID 和拒绝原因，使模型可以在下一步修正动作。
         */
        public static Outcome<?> rejected(ToolExecutionRequest call, String reason) {
            Rejection rejection = new Rejection("REJECTED", reason);
            return new Outcome<>(call, null, null, rejection, Json.stringify(rejection));
        }

        public boolean isRejected() { return value instanceof Rejection; }

        /**
         * 固定工作流没有模型继续纠正动作，遇到拒绝时直接报错。
         */
        public void requireSuccess() {
            if (isRejected()) throw new BizException(((Rejection) value).getReason());
        }
    }

    /**
     * 工具执行前的准备结果。授权或解码失败时记录原因，仍按原请求位置返回回执。
     */
    @Value
    private static class Invocation {
        private ToolExecutionRequest call;
        private ToolBinding<?, ?> binding;
        private Input input;

        /**
         * 用于批内去重和本轮复用的依赖键，试算等非缓存操作没有此键。
         */
        private Key key;
        private String label;
        private String rejection;
    }

    /**
     * 工作线程返回的只读结果或业务拒绝原因，统一交给调用线程处理。
     */
    @Value
    private static class ReadResult {
        private ToolResult.Read<?> value;
        private String rejection;

        /**
         * 并行查询结束后，在提交线程中按工具原序处理业务拒绝。
         */
        ToolResult.Read<?> requireValue() {
            if (rejection != null) throw new BizException(rejection);
            return value;
        }
    }

    public ToolExecutionResultMessage execute(ToolExecutionRequest call) {
        return executeWithResult(call).getMessage();
    }

    /**
     * 单次调用直接执行准备和合并，试算走这条路径。
     */
    public Outcome<?> executeWithResult(ToolExecutionRequest call) {
        return commit(prepare(call), null);
    }

    public List<ToolExecutionResultMessage> executeBatch(List<ToolExecutionRequest> calls, long remainingMillis)
            throws InterruptedException {
        return executeBatchWithResults(calls, remainingMillis).stream()
                .map(Outcome::getMessage).toList();
    }

    /**
     * 仅临时工作副本执行供应商读操作。整批完成后才按模型给定的顺序写入调用线程的状态。
     * 同一个依赖键只发起一次查询，但每个 tool_call_id 都有独立响应。
     */
    public List<Outcome<?>> executeBatchWithResults(List<ToolExecutionRequest> calls, long remainingMillis)
            throws InterruptedException {
        if (!calls.stream().allMatch(ToolExecutor::canBatch)) {
            return calls.stream().<Outcome<?>>map(call ->
                    Outcome.rejected(call, "本批均未执行。试算必须单独执行，请分轮调用。")).toList();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, remainingMillis));
        AgentSnapshot snapshot = readSnapshot();
        List<Invocation> requests = calls.stream().map(this::prepare).toList();
        Map<Key,ReadResult> results = readBatch.run(uncachedQueries(requests, snapshot), deadline);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return requests.stream().<Outcome<?>>map(request -> commit(request, results)).toList();
    }

    /**
     * 在分发前截取本批起始状态，让所有并行查询都基于同一份行程和偏好。
     */
    private AgentSnapshot readSnapshot() {
        State state = new AgentSnapshot.State(context.getTrip(), context.getPlan(), context.getTicket(),
                context.getOrder(), context.getHistory(), context.getSummary());
        return new AgentSnapshot(state, null);
    }

    /**
     * 过滤已拒绝或已有缓存的请求，相同依赖键只提交一个任务。
     */
    private Map<Key,Callable<ReadResult>> uncachedQueries(List<Invocation> requests, AgentSnapshot snapshot) {
        Map<Key,Callable<ReadResult>> queries = new LinkedHashMap<>();
        for (Invocation request : requests) {
            if (request.getRejection() != null || context.getGuard().lookup(request.getKey()) != null) continue;
            queries.putIfAbsent(request.getKey(), () -> read(request, snapshot));
        }
        return queries;
    }

    /**
     * 在隔离副本上完成查询。业务拒绝可反馈给模型，影响整轮执行的异常继续上抛。
     */
    private ReadResult read(Invocation request, AgentSnapshot snapshot) {
        TripTools local = new TripTools(context.readOnlyCopy(snapshot), suppliers);
        try {
            ToolResult.Read<?> value = request.getBinding().query(local, request.getInput());
            return new ReadResult(value, null);
        } catch (BizException invalid) {
            if (runFailure(invalid)) throw invalid;
            return new ReadResult(null, invalid.getMessage());
        }
    }

    /**
     * 运行失败交由上层决定重试或停止，不让模型把它当成参数错误反复查询。
     */
    private static boolean runFailure(BizException error) {
        switch (error.getKind()) {
            case TRANSIENT:
            case CONFIGURATION:
            case TURN_LIMIT:
                return true;
            default:
                return false;
        }
    }

    /**
     * 先核对本轮权限和工具是否已注册，再推送进度并解析参数。
     */
    private Invocation prepare(ToolExecutionRequest call) {
        ToolBinding<?, ?> binding = ToolBinding.find(call.name());
        if (context.getExecution() != null && !context.getExecution().getAllowedTools().contains(call.name()))
            return new Invocation(call, binding, null, null, null, "本轮未授权该操作，请在既定条件内规划。");
        if (binding == null) {
            context.progress("拒绝未知操作…");
            return new Invocation(call, null, null, null, "拒绝未知操作", "该操作未开放，不能修改订单或代替用户确认。");
        }
        String label = binding.getStep().value();
        context.progress(label + "…");
        return decode(call, binding, label);
    }

    /**
     * 参数校验通过后才生成依赖键，失败原因随原调用一起保留。
     */
    private Invocation decode(ToolExecutionRequest call, ToolBinding<?, ?> binding, String label) {
        try {
            /*
             * 在查缓存之前按工具实际参数类型解码一次，空参数工具也不能跳过校验。
             */
            Input input = binding.decode(call.arguments());
            Key key = binding.key(input, context);
            return new Invocation(call, binding, input, key, label, null);
        } catch (BizException invalid) {
            return new Invocation(call, binding, null, null, label, invalid.getMessage());
        }
    }

    /**
     * 整批查询完成后，依次合并结果并维护缓存与停滞判断。
     */
    private Outcome<?> commit(Invocation request, Map<Key, ReadResult> batch) {
        context.getTracker().startCall();
        String label = request.getLabel();
        try {
            ToolResult<?> result = resolve(request, batch);
            result.merge(context);
            if (context.getTracker().isCacheHit()) label += "（复用）";
            return recordSuccess(request, result, label);
        } catch (BizException problem) {
            if (runFailure(problem)) throw problem;
            return recordRejection(request.getCall(), label, problem.getMessage());
        }
    }

    /**
     * 先处理拒绝或缓存命中，再执行无缓存键的操作。新的只读结果来自单次查询或已完成的并行批次。
     */
    private ToolResult<?> resolve(Invocation request, Map<Key, ReadResult> batch) {
        if (request.getRejection() != null) throw new BizException(request.getRejection());
        Key key = request.getKey();
        ToolResult.Read<?> cached = context.getGuard().lookup(key);
        if (cached != null) {
            context.getTracker().reused();
            return cached;
        }
        if (key == null) return request.getBinding().invoke(tools, request.getInput());
        ToolResult.Read<?> fresh = batch == null
                ? request.getBinding().query(tools, request.getInput()) : batch.get(key).requireValue();
        context.getGuard().remember(key, fresh);
        return fresh;
    }

    /**
     * 记录用户可见的步骤和进度，另用完整回执判断这次调用是否带来新信息。
     */
    private Outcome<?> recordSuccess(Invocation request, ToolResult<?> result, String label) {
        String name = request.getCall().name();
        ExecutionStep step = result.describe(label, name);
        context.record(step);
        context.progress(label + " · " + step.getResult());
        Outcome<?> outcome = Outcome.success(request, result);
        context.getTracker().observe(name, outcome.getMessage().text());
        return outcome;
    }

    /**
     * 将拒绝原因反馈给模型并参与停滞判断，重复相同错误不会延长搜索。
     */
    private Outcome<?> recordRejection(ToolExecutionRequest call, String label, String reason) {
        if (label != null) context.record(new ExecutionStep(label, List.of(call.name()), reason));
        context.getTracker().observe(call.name(), reason);
        return Outcome.rejected(call, reason);
    }

    @Value
    private static class Rejection {
        private String status;
        private String reason;
    }

}
