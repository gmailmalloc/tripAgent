package trip.domain.memory;

import lombok.Value;

/**
 * 模型提出的一条偏好操作，经原文证据和版本校验后才能写入会话记忆。
 */
@Value
public class MemoryOperation {
    public enum Action { ADD, UPDATE, DELETE }
    private Action op;
    private String subject;
    private String key;
    private String value;

    /**
     * 更新和撤回时指向已有事实，新增时由程序分配编号。
     */
    private String targetId;

    /**
     * 模型看到的目标事实版本，用于拒绝基于过时记忆的修改。
     */
    private Integer expectedVersion;

    /**
     * 取自用户消息的原文片段，程序据此核对变更来源。
     */
    private String evidence;

    /**
     * 证据对应的消息编号，多条历史消息一起提取时用它区分来源。
     */
    private Integer source;
}
