package trip.domain.memory;

import lombok.Value;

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
}
