package trip.client.dto;

import lombok.Value;

import java.beans.ConstructorProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 一条用户消息计算完成后的结果，供会话层一次性提交。返回此对象时尚未写入会话。
 */
@Value
public class AgentResult {
    /**
     * 接续下一轮所需的业务状态、偏好和模型历史。
     */
    private AgentSnapshot snapshot;

    /**
     * 验收后的完整答复，用于保存本轮助手消息。
     */
    private String reply;

    /**
     * 可在对话页面回放的执行步骤，与模型请求中的工具消息分开保存。
     */
    private List<ExecutionStep> steps;

    @ConstructorProperties({"snapshot", "reply", "steps"})
    public AgentResult(AgentSnapshot snapshot, String reply, List<ExecutionStep> steps) {
        List<ExecutionStep> copy = new ArrayList<>(steps);
        copy.forEach(Objects::requireNonNull);
        this.snapshot = snapshot;
        this.reply = reply;
        this.steps = Collections.unmodifiableList(copy);
    }
}
