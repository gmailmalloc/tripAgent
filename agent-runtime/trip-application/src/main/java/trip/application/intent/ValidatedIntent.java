package trip.application.intent;

import lombok.Value;
import trip.client.json.JsonShape;
import trip.domain.memory.MemorySnapshot;
import trip.domain.trip.Trip;

/**
 * 校验阶段只生成候选值，澄清、失败或中断均不写入会话。
 */
@Value
public class ValidatedIntent implements JsonShape.FieldsOnly {
    /**
     * 保留原提案供路由读取，提取失败转为澄清时可能为空。
     */
    private IntentProposal request;

    /**
     * 当前行程合并本次修改后的候选值，路由也据此检查是否缺少出行条件。
     */
    private Trip candidate;

    /**
     * 已校验本次偏好操作后的记忆快照。
     */
    private MemorySnapshot memory;

    /**
     * 需要向用户追问的内容。非空时路由进入澄清分支。
     */
    private String question;

    public boolean isClarificationRequired() { return question != null; }
}
