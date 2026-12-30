package trip.application.agent;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.config.AgentPrompts;
import trip.application.config.AgentSettings;
import trip.application.memory.HistoryConsolidator;
import trip.application.memory.MemoryModelGateway;
import trip.application.memory.SummaryPolicy;

/**
 * 新建与恢复使用同一组组件，历史处理进度只属于当前回合。
 */
@Component
public class ContextManagerFactory {
    @Resource
    private ContextBudgetManager budget;

    /**
     * 将历史消息提取成偏好变更的模型接口。
     */
    @Resource
    private MemoryModelGateway summaries;

    /**
     * 控制旧消息何时整理、如何分批以及失败后何时重试。
     */
    @Resource
    private SummaryPolicy summaryPolicy;

    @Resource
    private AgentSettings settings;

    @Resource
    private AgentPrompts prompts;

    /**
     * 为本轮单独创建历史整理器，并与意图识别、规划共享同一份执行额度。
     */
    public ContextManager create(AgentContext state, String text, String modelName,
                                 ContextManager.Image saved) throws InterruptedException {
        HistoryConsolidator history = new HistoryConsolidator(summaries, budget, summaryPolicy, state.getResources());
        return new ContextManager(state, text, modelName, budget, history, settings, prompts.getPlanning(), saved);
    }
}
