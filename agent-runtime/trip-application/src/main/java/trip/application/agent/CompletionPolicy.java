package trip.application.agent;

import dev.langchain4j.agent.tool.ToolSpecification;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.ExecutionBudget.Stop;
import trip.application.config.AgentLoopProperties;
import trip.application.tool.ToolExecutor;
import trip.client.api.ToolContract;

import java.util.List;
import java.util.stream.Collectors;
import java.util.Optional;

/**
 * 规划节点的执行边界。决定本次是否还能询问模型，以及模型能看到哪些工具。
 */
@Component
public class CompletionPolicy {
    @Resource
    private AgentLoopProperties properties;

    /**
     * 超过最大轮数时终止并报错。连续无进展或到达交付边界时，直接使用已有结果。
     */
    Optional<Stop> stopBeforePlanning(AgentContext context, int turn, int callsUsed) {
        if (turn >= properties.getMaxTurns()) {
            throw new BizException("本次规划已达到 " + properties.getMaxTurns() + " 轮限制，未保存未完成的修改。请缩小调整范围。");
        }
        if (context.getTracker().getStagnant() >= properties.getStagnantBatches()) {
            return Optional.of(Stop.STAGNANT);
        }
        if (!hasPlanningTurn(turn) || callsUsed >= properties.getMaxCalls()) {
            return Optional.of(Stop.LIMIT);
        }
        return Optional.empty();
    }

    /**
     * 轮次从 0 开始，最后一轮只交付已有结果。
     */
    boolean hasPlanningTurn(int turn) {
        return turn < properties.getMaxTurns() - 1;
    }

    /**
     * 按本轮授权、剩余额度和真实候选动态提供菜单。读取工具互相独立，无固定调用顺序。
     */
    List<ToolSpecification> tools(AgentContext c) {
        return ToolExecutor.specifications().stream()
                .filter(t -> c.getExecution().getAllowedTools().contains(t.name()))
                .filter(t -> c.getResources().available(t.name()))
                .filter(t -> ready(t.name(), c))
                .collect(Collectors.toList());
    }

    private boolean ready(String tool, AgentContext state) {
        if (ToolContract.EVALUATE_ITINERARY.equals(tool))
            return state.getSearch().readyForEvaluation(state.getTrip());
        return true;
    }
}
