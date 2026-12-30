package trip.application.routing;

import lombok.Value;
import trip.application.intent.ValidatedIntent;

import java.beans.ConstructorProperties;
import java.util.Set;

/**
 * 一次路由的完整结果，随工作副本保存，恢复后可沿用同一执行路径和权限。
 */
@Value
public class ExecutionDecision {
    /**
     * 控制执行图下一步进入自主规划、固定工作流、查询还是澄清。
     */
    private Mode mode;

    /**
     * 由程序执行的具体业务流程，自主规划和澄清时为空。
     */
    private Workflow workflow;

    /**
     * 本轮经过校验的候选行程、偏好和澄清信息。
     */
    private ValidatedIntent intent;

    /**
     * 本轮允许调用的工具集合。模型规划时还会剔除单项额度已耗尽的工具。
     */
    private Set<String> allowedTools;

    public enum Mode { QUERY, WORKFLOW, AGENT, CLARIFY }
    public enum Workflow { QUERY, PREFERENCE, MODIFY, PREVIEW_QUOTE, CHAT }
    @ConstructorProperties({"mode", "workflow", "intent", "allowedTools"})
    public ExecutionDecision(Mode mode, Workflow workflow, ValidatedIntent intent, Set<String> allowedTools) {
        allowedTools = Set.copyOf(allowedTools);
        this.mode = mode;
        this.workflow = workflow;
        this.intent = intent;
        this.allowedTools = allowedTools;
    }
}
