package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Value;
import trip.domain.booking.BookingOrder;
import trip.domain.booking.BookingQuote;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;

import java.beans.ConstructorProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 对话轮次间的不可变快照。保留历史存储的 state / pending 层次。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@Value
public class AgentSnapshot {
    /**
     * 继续下一次对话所需的行程、预订结果、对话历史与记忆。
     */
    private State state;

    /**
     * 尚未确认或取消的报价，存在时普通消息入口暂停接受新任务。
     */
    private BookingQuote pending;

    @ConstructorProperties({"state", "pending"})
    public AgentSnapshot(State state, BookingQuote pending) {
        if (state == null) state = new State(Trip.empty(), null, null, null, Collections.emptyList());
        this.state = state;
        this.pending = pending;
    }

    private static <T> List<T> copy(List<T> items) {
        List<T> result = new ArrayList<>(items);
        result.forEach(Objects::requireNonNull);
        return Collections.unmodifiableList(result);
    }

    /**
     * 为新会话建立空行程和空历史，初始状态没有报价。
     */
    public static AgentSnapshot empty() {
        return new AgentSnapshot(null, null);
    }

    /**
     * 将分属不同聚合的已知状态组合为本轮输入。运行中的工具回执由执行图另行保存。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Value
    public static class State {
        private Trip trip;

        /**
         * 当前行程的试算结果，可用于后续查询、比较或报价。
         */
        private TripEvaluation plan;

        /**
         * 本次行程已核实的余票，行程条件改变后需要重新判断能否沿用。
         */
        private TicketAvailability ticket;

        /**
         * 已处理报价对应的订单，状态区分确认和取消。
         */
        private BookingOrder order;

        /**
         * 供意图识别、规划和记忆提取使用的历史，保留原来的消息顺序。
         */
        private List<HistoryMessage> messages;

        /**
         * 与历史对应的偏好事实及已处理范围。
         */
        private ConversationSummary summary;

        /**
         * 独立的饭店推荐列表，空列表在旧存储格式中可以省略。
         */
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        private List<Restaurant> restaurants;

        public State(Trip trip, TripEvaluation plan, TicketAvailability ticket,
                     BookingOrder order, List<HistoryMessage> messages, ConversationSummary summary) {
            this(trip,plan,ticket,order,messages,summary,Collections.emptyList());
        }

        public State(Trip trip, TripEvaluation plan, TicketAvailability ticket,
                     BookingOrder order, List<HistoryMessage> messages) {
            this(trip, plan, ticket, order, messages, null);
        }

        /**
         * 行程或列表缺失时分别使用空行程和空列表，复制列表后按历史长度校验摘要进度。
         */
        @ConstructorProperties({"trip", "plan", "ticket", "order", "messages", "summary", "restaurants"})
        public State(Trip trip, TripEvaluation plan, TicketAvailability ticket, BookingOrder order,
                List<HistoryMessage> messages, ConversationSummary summary, List<Restaurant> restaurants) {
            if (trip == null) trip = Trip.empty();
            restaurants = restaurants == null ? Collections.emptyList() : copy(restaurants);
            messages = messages == null ? Collections.emptyList() : copy(messages);
            summary = summaryForHistory(summary, messages.size());
            this.trip = trip.itinerary();
            this.plan = plan;
            this.ticket = ticket;
            this.order = order;
            this.messages = messages;
            this.summary = summary;
            this.restaurants = restaurants;
        }

        /**
         * 传输层仍沿用独立字段，应用层从这里取回完整聚合。
         */
        public Trip restoreTrip() {
            return Trip.restore(trip, plan, ticket, restaurants);
        }

        public static State from(Trip trip, BookingOrder order, List<HistoryMessage> messages,
                                 ConversationSummary summary) {
            return new State(trip, trip.getPlan(), trip.getTicket(), order, messages, summary, trip.getRestaurants());
        }

        /**
         * 摘要位置超出已有历史时从头整理，避免旧游标跳过尚未处理的消息。
         */
        private static ConversationSummary summaryForHistory(ConversationSummary summary, int size) {
            if (summary == null || summary.getCoveredMessages() < 0 || summary.getCoveredMessages() > size)
                return ConversationSummary.empty(0);
            return summary;
        }
    }

    /**
     * 构建模型请求使用的消息，不包含界面展示的步骤和时间。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @Value
    public static class HistoryMessage {
        private String role;
        private String content;

        /**
         * 控制后续摘要是否需要从本条消息中提取偏好，未提供时沿用默认值。
         */
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        private boolean skipMemory;

        public HistoryMessage(String role, String content) { this(role, content, false); }

        @ConstructorProperties({"role","content","skipMemory"})
        public HistoryMessage(String role, String content, boolean skipMemory) {
            this.role = role;
            this.content = content;
            this.skipMemory = skipMemory;
        }
    }
}
