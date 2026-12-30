package trip.client.dto;

import trip.domain.conversation.ChatSession.Summary;
import trip.domain.memory.MemorySnapshot;

import java.beans.ConstructorProperties;

/**
 * 摘要记录处理游标、偏好与失败后重试位置。
 */
public final class ConversationSummary extends Summary {
    @ConstructorProperties({"coveredMessages", "memory", "retryPending", "deferUntilMessage"})
    public ConversationSummary(int coveredMessages, MemorySnapshot memory, boolean retryPending, int deferUntilMessage) {
        super(coveredMessages, memory, retryPending, deferUntilMessage);
    }

    /**
     * 将领域摘要转换成请求快照，保留事实版本、已处理范围和重试进度。
     */
    static ConversationSummary from(Summary value) {
        if (value instanceof ConversationSummary) return (ConversationSummary) value;
        return new ConversationSummary(value.getCoveredMessages(), value.getMemory(),
                value.isRetryPending(), value.getDeferUntilMessage());
    }

    public static ConversationSummary empty(int offset) {
        return new ConversationSummary(offset, MemorySnapshot.EMPTY, false, 0);
    }

    /**
     * 首次失败标记待重试，再次失败时推迟到指定的历史位置。期间保留上次成功的偏好和游标。
     */
    public ConversationSummary retry(int end, int delay) {
        return new ConversationSummary(getCoveredMessages(), getMemory(), true, isRetryPending() ? Math.addExact(end, delay) : 0);
    }

    /**
     * 处理范围向前推进后清除重试标记。仅更新偏好且游标未变时，保留原有重试进度。
     */
    public ConversationSummary advance(int through, MemorySnapshot next) {
        boolean sameCursor = through == getCoveredMessages();
        return new ConversationSummary(through, next, sameCursor && isRetryPending(),
                sameCursor ? getDeferUntilMessage() : 0);
    }
}
