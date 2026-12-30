package trip.application.config;

import lombok.Value;

/**
 * 同一组循环约束同时用于规划、执行图和工具额度校验。
 */
@Value
public class AgentLoopProperties {
    /**
     * 一条用户消息触发的最大决策次数，最后一次预留给结果交付。
     */
    private int maxTurns;

    /**
     * 本轮可请求的工具总次数，批量调用按请求逐个计数。
     */
    private int maxCalls;

    /**
     * 连续多少批工具没有返回新信息后结束搜索。
     */
    private int stagnantBatches;

    /**
     * 意图提取及纠正共用的尝试次数上限。
     */
    private int intentAttempts;

    /**
     * 执行图的步数上限，包含意图识别、路由及工具执行等节点。
     */
    private int graphSteps;

    /**
     * 单次模型请求遇到瞬时故障后可追加的重试次数。
     */
    private int modelRetries;

    /**
     * 重试前的等待时间，单位为毫秒。
     */
    private int retryDelay;

    /**
     * 等待后仍需为下次尝试保留的最短时间，单位为毫秒。
     */
    private int retryReserve;
}
