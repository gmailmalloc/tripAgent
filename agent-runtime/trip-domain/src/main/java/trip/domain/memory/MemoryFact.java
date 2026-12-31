package trip.domain.memory;

import lombok.Value;
import trip.BizException;

import java.util.Objects;
import java.util.UUID;

/**
 * 保留删除标记，迟到的历史摘要不能把已经删除的偏好重新写回来。
 */
@Value
public class MemoryFact {
    /**
     * 事实的稳定标识，在更新和撤回后仍保留。
     */
    private String id;

    /**
     * 单条偏好的版本，修改时必须与调用方提供的预期版本一致。
     */
    private int version;

    /**
     * 偏好的归属对象，例如同行人中的某位成员。
     */
    private String subject;
    private String key;
    private String value;

    /**
     * 支持最近一次变更的原文片段，用于判断后续历史摘要的覆盖范围。
     */
    private String evidence;

    /**
     * 证据在会话历史中的消息编号，从 1 开始，用于比较新旧变更的先后。
     */
    private int source;

    /**
     * 只有生效中的偏好才参与推荐并提供给模型。
     */
    private boolean active;

    /**
     * 新增时由领域模型生成稳定编号，模型只能提供偏好和来源证据。
     */
    public static MemoryFact create(MemoryOperation op, int source) {
        return new MemoryFact(UUID.randomUUID().toString(), 1, op.getSubject(), op.getKey(),
                op.getValue(), op.getEvidence(), source, true);
    }

    /**
     * 更新或撤回保留原主体、主题及编号。用户重新声明已撤回的偏好时沿用原编号继续推进版本。
     */
    public MemoryFact revise(MemoryOperation op, int nextSource) {
        if (op.getOp() == MemoryOperation.Action.ADD) {
            if (active && value.equals(op.getValue())) return this;
            if (active) throw new BizException("已有同名偏好，请使用 UPDATE 并提供当前版本。");
        } else if (!active || !id.equals(op.getTargetId()) || !Objects.equals(op.getExpectedVersion(), version)) {
            throw new BizException("偏好不存在或版本已变更。");
        }
        boolean retained = op.getOp() != MemoryOperation.Action.DELETE;
        return new MemoryFact(id, Math.incrementExact(version), subject, key,
                retained ? op.getValue() : value, op.getEvidence(), nextSource, retained);
    }

    /**
     * 一轮可连续处理多条证据，允许版本跨步前进，但不允许丢失事实或回退到更早的证据。
     */
    public void requireSuccessor(MemoryFact next) {
        if (equals(next)) return;
        if (next == null || !id.equals(next.id) || !subject.equals(next.subject) || !key.equals(next.key)
                || next.version <= version || next.source <= source)
            throw new BizException(409, "偏好事实已变化，请重新读取会话。");
    }
}
