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

    @Override
    public ConversationSummary retry(int end, int delay) {
        return from(super.retry(end, delay));
    }

    @Override
    public ConversationSummary advance(int through, MemorySnapshot next) {
        return from(super.advance(through, next));
    }
}
