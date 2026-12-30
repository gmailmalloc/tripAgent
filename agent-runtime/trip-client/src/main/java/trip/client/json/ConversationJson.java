package trip.client.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.module.SimpleModule;
import trip.domain.conversation.ChatSession;
import trip.domain.memory.MemorySnapshot;

import java.beans.ConstructorProperties;
import java.util.List;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY;
import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

/**
 * 按旧会话字段调用原构造器，保留根的版本、历史和偏好校验。
 */
final class ConversationJson {
    private ConversationJson() {}

    /**
     * 为会话根及其嵌套对象注册构造参数和字段规则，读取旧数据时仍经过领域构造器。
     */
    static void register(SimpleModule module) {
        module.setMixInAnnotation(ChatSession.class, SessionFields.class);
        module.setMixInAnnotation(ChatSession.Message.class, MessageFields.class);
        module.setMixInAnnotation(ChatSession.Step.class, StepFields.class);
        module.setMixInAnnotation(ChatSession.HistoryMessage.class, HistoryFields.class);
        module.setMixInAnnotation(ChatSession.Summary.class, SummaryFields.class);
    }

    /**
     * 把持久化的会话字段映射到领域构造器，行程和预订只保存引用。
     */
    private abstract static class SessionFields {
        @ConstructorProperties({"id", "title", "updatedAt", "version", "messages", "history", "summary", "tripId", "quoteId"})
        SessionFields(String id, String title, double updatedAt, long version, List<ChatSession.Message> messages,
                      List<ChatSession.HistoryMessage> history, ChatSession.Summary summary, String tripId, String quoteId) {}
    }

    /**
     * 展示消息允许读取额外字段，没有公开执行步骤时省略步骤列表。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private abstract static class MessageFields {
        @JsonInclude(NON_EMPTY)
        private List<ChatSession.Step> steps;

        @ConstructorProperties({"role", "content", "at", "steps"})
        MessageFields(String role, String content, double at, List<? extends ChatSession.Step> steps) {}
    }

    @JsonInclude(NON_NULL)
    private abstract static class StepFields {
        @ConstructorProperties({"label", "tasks", "result"})
        StepFields(String label, List<String> tasks, String result) {}
    }

    /**
     * 模型历史保留是否跳过记忆提取的标记，默认值无需额外写入。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private abstract static class HistoryFields {
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        private boolean skipMemory;

        @ConstructorProperties({"role", "content", "skipMemory"})
        HistoryFields(String role, String content, boolean skipMemory) {}
    }

    /**
     * 将偏好事实、已覆盖消息数和摘要重试位置一起还原。
     */
    @JsonInclude(NON_EMPTY)
    private abstract static class SummaryFields {
        @ConstructorProperties({"coveredMessages", "memory", "retryPending", "deferUntilMessage"})
        SummaryFields(int coveredMessages, MemorySnapshot memory, boolean retryPending, int deferUntilMessage) {}
    }
}
