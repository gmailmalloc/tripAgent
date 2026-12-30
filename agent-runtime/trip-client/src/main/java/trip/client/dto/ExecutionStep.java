package trip.client.dto;

import java.beans.ConstructorProperties;
import java.util.List;

/**
 * 网页对外步骤沿用会话中允许公开的字段。
 */
public final class ExecutionStep extends trip.domain.conversation.ChatSession.Step {
    @ConstructorProperties({"label", "tasks", "result"})
    public ExecutionStep(String label, List<String> tasks, String result) {
        super(label, tasks, result);
    }

    /**
     * 从已保存的会话步骤还原页面展示数据，沿用原步骤的名称、任务列表和结果。
     */
    static ExecutionStep from(trip.domain.conversation.ChatSession.Step step) {
        if (step instanceof ExecutionStep) return (ExecutionStep) step;
        return new ExecutionStep(step.getLabel(), step.getTasks(), step.getResult());
    }
}
