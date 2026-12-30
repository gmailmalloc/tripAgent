package trip.domain.conversation;

import trip.BizException;
import trip.domain.memory.MemorySnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 会话与偏好聚合。根拥有消息、用户事实及模型记忆，跨上下文只保存行程和报价标识。
 * 一轮完成后才能追加整对消息、更新记忆和推进会话版本。
 */
public final class ChatSession {
    private static final int MAX_TITLE_LENGTH = 24;
    private final String id;
    private final String title;
    private final double updatedAt;

    /**
     * 会话更新时递增。提交新回合和恢复未完成任务都需要核对这一版本。
     */
    private final long version;

    /**
     * 供页面展示的完整问答，包含时间和可见的执行步骤。
     */
    private final List<Message> messages;

    /**
     * 用于构建模型上下文和提取偏好的历史，位置决定偏好证据的来源编号。
     */
    private final List<HistoryMessage> history;

    /**
     * 已处理的历史范围、偏好快照以及提取失败后的重试进度。
     */
    private final Summary summary;

    /**
     * 指向行程聚合的标识，尚未形成行程时可为空。
     */
    private final String tripId;

    /**
     * 指向当前关联的预订，审批状态由预订聚合维护。
     */
    private final String quoteId;

    public ChatSession(String id, String title, double updatedAt, long version, List<Message> messages,
                       List<HistoryMessage> history, Summary summary, String tripId, String quoteId) {
        if (id == null || id.trim().isEmpty() || version < 0) throw new BizException("会话标识或版本无效。");
        this.id = id;
        this.title = title;
        this.updatedAt = updatedAt;
        this.version = version;
        this.messages = immutable(messages);
        this.history = immutable(history);
        this.summary = summaryForHistory(summary, this.history.size());
        this.tripId = tripId;
        this.quoteId = quoteId;
    }

    /**
     * 摘要缺失或处理位置超出历史范围时回到空摘要，避免错误地跳过原始消息。
     */
    private static Summary summaryForHistory(Summary summary, int historySize) {
        if (summary == null || summary.getCoveredMessages() < 0 || summary.getCoveredMessages() > historySize)
            return Summary.empty();
        return summary;
    }

    public static ChatSession create(String id, double now) {
        return new ChatSession(id, "新对话", now, 0, Collections.emptyList(), Collections.emptyList(),
                Summary.empty(), null, null);
    }

    /**
     * 更新同一会话的标题、时间和版本，保留已有对话、记忆和关联关系。
     */
    public ChatSession withHeader(String id, String title, long version, double updatedAt) {
        if (!this.id.equals(id)) throw new BizException("会话内容与存储标识不一致。");
        return new ChatSession(id, title, updatedAt, version, messages, history, summary, tripId, quoteId);
    }

    /**
     * 更新行程和报价引用，引用未变时直接复用当前会话。
     */
    public ChatSession withReferences(String nextTripId, String nextQuoteId) {
        if (Objects.equals(tripId, nextTripId) && Objects.equals(quoteId, nextQuoteId)) return this;
        return new ChatSession(id, title, updatedAt, version, messages, history, summary, nextTripId, nextQuoteId);
    }

    /**
     * 校验用户和助手消息成对出现，再一起更新展示记录、模型历史、偏好摘要和聚合引用。
     * 以助手答复时间作为会话更新时间，整个回合只推进一次会话版本。
     */
    public ChatSession appendTurn(Message user, Message assistant, String tripTitle, List<HistoryMessage> nextHistory,
                                  Summary nextSummary, String nextTripId, String nextQuoteId) {
        validateTurn(user, assistant);
        List<Message> updated = new ArrayList<>(messages);
        updated.add(user);
        updated.add(assistant);
        String nextTitle = tripTitle == null ? fallbackTitle(user.getContent()) : tripTitle;
        return new ChatSession(id, nextTitle, assistant.getAt(), Math.incrementExact(version), updated,
                nextHistory, nextSummary, nextTripId, nextQuoteId);
    }

    private void validateTurn(Message user, Message assistant) {
        if (!"user".equals(user.getRole()) || !"assistant".equals(assistant.getRole())
                || user.getContent() == null || assistant.getContent() == null)
            throw new BizException("会话必须成对追加用户消息和助手回复。");
    }

    /**
     * 无法生成行程标题时，新会话从首条输入按码点截取标题，后续回合保留原标题。
     */
    private String fallbackTitle(String input) {
        if (version != 0) return title;
        String label = input.replaceAll("(?U)\\s+", " ").trim();
        return label.substring(0, label.offsetByCodePoints(0, Math.min(MAX_TITLE_LENGTH, label.codePointCount(0, label.length()))));
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public double getUpdatedAt() { return updatedAt; }
    public long getVersion() { return version; }
    public List<Message> getMessages() { return messages; }
    public List<HistoryMessage> getHistory() { return history; }
    public Summary getSummary() { return summary; }
    public String getTripId() { return tripId; }
    public String getQuoteId() { return quoteId; }

    private static <T> List<T> immutable(List<? extends T> input) {
        return input == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(input));
    }

    /**
     * 显示给用户的消息包含公开的执行步骤，模型历史不保存该列表。
     */
    public static final class Message {
        private final String role;
        private final String content;
        private final double at;
        private final List<Step> steps;

        public Message(String role, String content, double at, List<? extends Step> steps) {
            this.role = role;
            this.content = content;
            this.at = at;
            this.steps = immutable(steps);
        }

        public String getRole() { return role; }
        public String getContent() { return content; }
        public double getAt() { return at; }
        public List<Step> getSteps() { return steps; }
    }

    /**
     * 记录用户可见的动作、所用工具和结果摘要，供历史会话回放。
     */
    public static class Step {
        private final String label;
        private final List<String> tasks;
        private final String result;

        public Step(String label, List<String> tasks, String result) {
            this.label = label;
            this.tasks = tasks == null ? null : immutable(tasks);
            this.result = result;
        }

        public String getLabel() { return label; }
        public List<String> getTasks() { return tasks; }
        public String getResult() { return result; }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Step)) return false;
            Step that = (Step) other;
            return Objects.equals(label, that.label) && Objects.equals(tasks, that.tasks)
                    && Objects.equals(result, that.result);
        }

        @Override public int hashCode() { return Objects.hash(label, tasks, result); }
    }

    /**
     * 构建模型上下文所需的历史消息，保留角色、原文和后续提取偏好时的处理标记。
     */
    public static final class HistoryMessage {
        private final String role;
        private final String content;

        /**
         * 只控制是否跳过对这条原文的偏好提取，消息仍保留在对话历史中。
         */
        private final boolean skipMemory;

        public HistoryMessage(String role, String content) { this(role, content, false); }
        public HistoryMessage(String role, String content, boolean skipMemory) {
            this.role = role;
            this.content = content;
            this.skipMemory = skipMemory;
        }
        public boolean isSkipMemory() { return skipMemory; }

        public String getRole() { return role; }
        public String getContent() { return content; }
    }

    /**
     * 游标与事实快照一起提交，同一事实只能有一个当前版本。
     */
    public static class Summary {
        /**
         * 已经连续处理完的历史消息条数，下一次整理从这个位置继续。
         */
        private final int coveredMessages;

        /**
         * 与当前历史处理进度对应的偏好事实，包括已撤回的版本。
         */
        private final MemorySnapshot memory;

        /**
         * 标记上次未完成的摘要批次，后续可缩小范围重试。
         */
        private final boolean retryPending;

        /**
         * 历史处理位置达到此消息数后，才允许再次尝试先前失败的提取。
         */
        private final int deferUntilMessage;

        public Summary(int coveredMessages, MemorySnapshot memory, boolean retryPending, int deferUntilMessage) {
            this.coveredMessages = coveredMessages;
            this.memory = memory == null ? MemorySnapshot.EMPTY : memory;
            this.retryPending = retryPending;
            this.deferUntilMessage = deferUntilMessage;
            Set<String> ids = new HashSet<>();
            this.memory.getFacts().forEach(fact -> {
                if (!ids.add(fact.getId())) throw new BizException("同一会话中存在重复的记忆标识。");
            });
        }

        private static Summary empty() {
            return new Summary(0, MemorySnapshot.EMPTY, false, 0);
        }

        public int getCoveredMessages() { return coveredMessages; }
        public MemorySnapshot getMemory() { return memory; }
        public boolean isRetryPending() { return retryPending; }
        public int getDeferUntilMessage() { return deferUntilMessage; }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Summary)) return false;
            Summary that = (Summary) other;
            return coveredMessages == that.coveredMessages && Objects.equals(memory, that.memory)
                    && retryPending == that.retryPending && deferUntilMessage == that.deferUntilMessage;
        }

        @Override public int hashCode() {
            return Objects.hash(coveredMessages, memory, retryPending, deferUntilMessage);
        }
    }
}
