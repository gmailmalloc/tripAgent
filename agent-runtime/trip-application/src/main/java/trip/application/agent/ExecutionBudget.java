package trip.application.agent;

import lombok.Getter;
import lombok.Value;
import trip.BizException;
import trip.client.json.JsonShape;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 一条用户消息共用一份执行额度。由执行图的调用线程更新，模型和工具工作线程不修改它。
 * 只记录执行控制和中断恢复所需的数据，模型调用由 ModelInvoker 负责。
 */
public final class ExecutionBudget {
    /**
     * 整轮停止原因，供结果交付和恢复后的摘要日志使用。
     */
    public enum Stop { ANSWER, MISSING, CONFLICT, STAGNANT, LIMIT, CLARIFY, WORKFLOW, FAILURE }

    /**
     * 写入图检查点和失败用量表的快照。只保存累计耗时，不持久化 JVM 的时钟起点。
     */
    @Value
    public static class Image implements JsonShape.ExecutionUsage {
        private long elapsedMillis;
        private int requests;
        private long inputTokens;
        private long outputTokens;
        private Map<String,Integer> toolCalls;
        private Stop stop;
    }

    /**
     * 整轮共享的时长、Token、模型请求和各工具次数上限。
     */
    private final RunLimits limits;

    /**
     * 全部工具共享的次数上限，单个工具还要满足自己的上限。
     */
    private final int maxToolCalls;

    /**
     * 当前执行段的单调时钟起点，恢复后重新计时。
     */
    private final long startedNanos = System.nanoTime();

    /**
     * 恢复前已消耗的执行时间，暂停等待恢复的时间不计入额度。
     */
    private final long previousMillis;

    /**
     * 每次尝试都占用请求次数，包含失败和重试。
     */
    @Getter
    private int requests;

    /**
     * 仅用于跨线程关联性能记录，不加入业务快照。
     */
    @Getter
    private final String turnId;

    /**
     * 累计消耗量，输入和输出共同扣减同一 Token 上限。
     */
    private long inputTokens;
    private long outputTokens;

    /**
     * 按工具名累计已预占的次数，重复调用命中缓存也占用额度。
     */
    private final Map<String,Integer> toolCalls = new HashMap<>();
    private Stop stop;

    ExecutionBudget(RunLimits limits, int maxToolCalls, Image saved, String turnId) {
        this.turnId = turnId;
        this.limits = limits;
        this.maxToolCalls = maxToolCalls;
        previousMillis = saved == null ? 0 : saved.getElapsedMillis();
        if (saved != null) {
            requests = saved.getRequests();
            inputTokens = saved.getInputTokens();
            outputTokens = saved.getOutputTokens();
            toolCalls.putAll(saved.getToolCalls());
            stop = saved.getStop();
        }
    }

    /**
     * 并行只读工具使用隔离的工作副本。整批额度在分发前已由主线程扣除。
     */
    ExecutionBudget forRead() {
        return new ExecutionBudget(limits, maxToolCalls, null, turnId);
    }

    /**
     * 固化当前累计用量，复制工具计数以免后续调用改变已保存的检查点。
     */
    public Image getImage() {
        return new Image(elapsedMillis(), requests, inputTokens, outputTokens, Map.copyOf(toolCalls), stop);
    }

    private long elapsedMillis() {
        return previousMillis + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    /**
     * 每次调度前重新计算剩余时长，模型和工具等待共用同一时限。
     */
    public long getRemainingMillis() {
        long remaining = limits.getTimeout().toMillis() - elapsedMillis();
        if (remaining < 1) throw exhausted("执行时间");
        return remaining;
    }

    /**
     * 先为输入留出空间，再限制本次输出。额度不足时不增加请求次数。
     */
    int reserveModelCall(int promptTokens, int requestedOutput) {
        getRemainingMillis();
        if (requests >= limits.getModelRequests()) throw exhausted("模型请求次数");
        long remaining = limits.getTokens() - inputTokens - outputTokens - promptTokens;
        long allowance = Math.min(requestedOutput, remaining);
        if (allowance <= 0) throw exhausted(" Token ");
        requests++;
        return (int) allowance;
    }

    /**
     * 本次调用结束后才累计用量，避免将预估输入和服务端返回的用量重复计入。
     */
    void recordTokens(int input, int output) {
        inputTokens += input;
        outputTokens += output;
    }

    /**
     * 给规划模型展示工具前先过滤已用尽的单项额度，执行前仍需整批校验。
     */
    boolean available(String tool) {
        return toolCalls.getOrDefault(tool, 0) < toolLimit(tool);
    }

    /**
     * 整批通过才提交计数，防止某个工具超限后其余工具仍被扣减。
     */
    public void reserveTools(List<String> names) {
        getRemainingMillis();
        int used = toolCalls.values().stream().mapToInt(Integer::intValue).sum();
        if (used + names.size() > maxToolCalls) throw exhausted("工具次数");

        Map<String,Integer> next = new HashMap<>(toolCalls);
        for (String name : names) {
            if (next.merge(name, 1, Integer::sum) > toolLimit(name)) throw exhausted("单工具次数");
        }
        toolCalls.putAll(next);
    }

    private int toolLimit(String name) {
        return limits.getToolLimits().getOrDefault(name, maxToolCalls);
    }

    public void stop(Stop reason) { stop = reason; }

    static BizException exhausted(String resource) {
        return new BizException(408, "已达本轮" + resource + "上限。请缩小任务范围。", BizException.Kind.TURN_LIMIT);
    }
}
