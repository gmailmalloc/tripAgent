package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import trip.domain.booking.BookingQuote;
import trip.domain.conversation.ChatSession.HistoryMessage;
import trip.domain.trip.Trip;

import java.beans.ConstructorProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 客户端组合视图。会话根只保存跨域引用，快照在本次请求中装配。
 */
public final class ChatSession {
    /**
     * 负责追加问答和推进会话版本的领域聚合根，组合视图对外按原有字段展开。
     */
    @JsonIgnore private final trip.domain.conversation.ChatSession conversation;

    /**
     * 加载行程时读到的仓储版本，提交时用于乐观锁检查。
     */
    @JsonIgnore private final long tripStorageVersion;

    /**
     * 加载预订时读到的版本，用于区分新建报价和处理已有报价。
     */
    @JsonIgnore private final long bookingStorageVersion;

    /**
     * 由会话、行程和预订共同组装的本轮起始状态或待提交结果。
     */
    private final AgentSnapshot snapshot;

    /**
     * 最近关联的报价。审批后即使已无待确认报价，仍可据此还原订单所用的价格。
     */
    private final BookingQuote quote;

    /**
     * 从原有组合视图还原会话引用。输入没有独立的仓储版本时，将两个版本初始化为未保存状态。
     */
    @ConstructorProperties({"id", "title", "updatedAt", "version", "messages", "snapshot", "quote"})
    public ChatSession(String id, String title, double updatedAt, long version,
                       List<Message> messages, AgentSnapshot snapshot, BookingQuote quote) {
        this.snapshot = snapshot == null ? AgentSnapshot.empty() : snapshot;
        this.quote = quote;
        this.tripStorageVersion = -1;
        this.bookingStorageVersion = -1;
        AgentSnapshot.State state = this.snapshot.getState();
        BookingQuote current = this.snapshot.getPending() == null ? quote : this.snapshot.getPending();
        this.conversation = new trip.domain.conversation.ChatSession(id, title, updatedAt, version,
                domainMessages(messages), domainHistory(state), state.getSummary(), state.getTrip().getTripId(),
                current == null ? null : current.getQuoteId());
    }

    private ChatSession(trip.domain.conversation.ChatSession root, AgentSnapshot snapshot,
                        BookingQuote quote, long tripStorageVersion, long bookingStorageVersion) {
        this.conversation = root;
        this.snapshot = snapshot;
        this.quote = quote;
        this.tripStorageVersion = tripStorageVersion;
        this.bookingStorageVersion = bookingStorageVersion;
    }

    /**
     * 从仓储读取后将会话根、业务快照、报价及两个仓储版本组合成请求视图。
     */
    public static ChatSession from(trip.domain.conversation.ChatSession root, AgentSnapshot snapshot,
                                   BookingQuote quote, long tripStorageVersion, long bookingStorageVersion) {
        return new ChatSession(root, snapshot, quote, tripStorageVersion, bookingStorageVersion);
    }

    public trip.domain.conversation.ChatSession getConversation() { return conversation; }

    /**
     * 按本次实际要保存的行程和报价标识更新会话引用。
     */
    public trip.domain.conversation.ChatSession conversation(String tripId, String quoteId) {
        return conversation.withReferences(tripId, quoteId);
    }

    public long getTripStorageVersion() { return tripStorageVersion; }
    public long getBookingStorageVersion() { return bookingStorageVersion; }
    public String getId() { return conversation.getId(); }
    public String getTitle() { return conversation.getTitle(); }
    public double getUpdatedAt() { return conversation.getUpdatedAt(); }
    public long getVersion() { return conversation.getVersion(); }
    public AgentSnapshot getSnapshot() { return snapshot; }
    public BookingQuote getQuote() { return quote; }

    public List<Message> getMessages() {
        return Collections.unmodifiableList(conversation.getMessages().stream().map(Message::from).collect(Collectors.toList()));
    }

    /**
     * 按原顺序转换领域历史，保留每条消息的偏好提取标记。
     */
    public static List<AgentSnapshot.HistoryMessage> history(trip.domain.conversation.ChatSession root) {
        return root.getHistory().stream().map(h -> new AgentSnapshot.HistoryMessage(h.getRole(), h.getContent(), h.isSkipMemory()))
                .collect(Collectors.toList());
    }

    public static ConversationSummary summary(trip.domain.conversation.ChatSession root) {
        return ConversationSummary.from(root.getSummary());
    }

    private static List<trip.domain.conversation.ChatSession.Message> domainMessages(List<Message> messages) {
        return messages == null ? Collections.emptyList()
                : messages.stream().map(Message::toDomain).collect(Collectors.toList());
    }

    private static List<HistoryMessage> domainHistory(AgentSnapshot.State state) {
        return state.getMessages().stream().map(h -> new HistoryMessage(h.getRole(), h.getContent(), h.isSkipMemory())).collect(Collectors.toList());
    }

    /**
     * 把完整答复和公开步骤交给 {@link trip.domain.conversation.ChatSession#appendTurn}，生成下一版会话。
     * 保留读取时的行程和预订仓储版本，提交时再检查并更新。
     */
    public ChatSession next(String text, double started, double finished, AgentResult result) {
        AgentSnapshot next = result.getSnapshot();
        BookingQuote latest = quoteAfter(next);
        Trip trip = next.getState().getTrip();
        trip.domain.conversation.ChatSession updated = conversation.appendTurn(
                new trip.domain.conversation.ChatSession.Message("user", text, started, Collections.emptyList()),
                new trip.domain.conversation.ChatSession.Message("assistant", result.getReply(), finished, result.getSteps()),
                titleFor(trip), domainHistory(next.getState()), next.getState().getSummary(),
                trip.getTripId(), latest == null ? null : latest.getQuoteId());
        return from(updated, next, latest, tripStorageVersion, bookingStorageVersion);
    }

    /**
     * 待确认时采用新报价，已产生订单时保留原报价，未关联预订时返回空值。
     */
    private BookingQuote quoteAfter(AgentSnapshot next) {
        BookingQuote pending = next.getPending();
        return pending == null && next.getState().getOrder() != null ? quote : pending;
    }

    /**
     * 按已知条件生成行程标题。还没有目的地时交由会话根决定默认标题。
     */
    private static String titleFor(Trip trip) {
        if (trip.getDestination() == null || trip.getDestination().isEmpty()) return null;
        String label = trip.getDestination();
        if (trip.getDays() != null) label += " · " + trip.getDays() + " 天";
        if (trip.getQty() != null) label += " · " + trip.getQty() + " 人";
        if (trip.getStartDate() != null) label += " · " + trip.getStartDate();
        return label;
    }

    /**
     * 供页面查看的历史消息，包含发送时间和用户可见的执行步骤。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Message {
        private final String role;
        private final String content;
        private final double at;
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        private final List<ExecutionStep> steps;

        @ConstructorProperties({"role", "content", "at", "steps"})
        public Message(String role, String content, double at, List<ExecutionStep> steps) {
            this.role = role;
            this.content = content;
            this.at = at;
            this.steps = steps == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(steps));
        }

        private static Message from(trip.domain.conversation.ChatSession.Message m) {
            return new Message(m.getRole(), m.getContent(), m.getAt(),
                    m.getSteps().stream().map(ExecutionStep::from).collect(Collectors.toList()));
        }

        private trip.domain.conversation.ChatSession.Message toDomain() {
            return new trip.domain.conversation.ChatSession.Message(role, content, at, steps);
        }

        public String getRole() { return role; }
        public String getContent() { return content; }
        public double getAt() { return at; }
        public List<ExecutionStep> getSteps() { return steps; }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Message)) return false;
            Message that = (Message) other;
            return Double.compare(at, that.at) == 0 && Objects.equals(role, that.role)
                    && Objects.equals(content, that.content) && steps.equals(that.steps);
        }

        @Override public int hashCode() { return Objects.hash(role, content, at, steps); }
    }
}
