package trip.application.agent;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.config.AgentLoopProperties;

/**
 * 执行额度按回合创建或从检查点恢复，工厂本身不持有计数。
 */
@Component
public class ExecutionBudgetFactory {
    /**
     * 全局执行时限、模型用量和各工具上限，供每轮新建账本时使用。
     */
    @Resource
    private RunLimits limits;

    /**
     * 提供所有工具共用的调用次数上限。
     */
    @Resource
    private AgentLoopProperties properties;

    /**
     * 配置装配完成后，拒绝超出全局工具额度的单项上限。
     */
    @PostConstruct
    void validateLimits() {
        if (limits.getToolLimits().values().stream().anyMatch(n -> n > properties.getMaxCalls()))
            throw new IllegalArgumentException("单工具额度超过本轮工具总次数上限");
    }

    /**
     * 新回合传入 null，恢复的回合沿用快照中已有的消耗。
     */
    public ExecutionBudget create(ExecutionBudget.Image saved) {
        return create(saved, "local");
    }

    public ExecutionBudget create(ExecutionBudget.Image saved, String runId) {
        return new ExecutionBudget(limits, properties.getMaxCalls(), saved, RunTimer.turnId(runId));
    }
}
