package trip.application.service;

import lombok.Value;
import trip.client.dto.AgentSnapshot.State;
import trip.client.dto.ChatSession;
import trip.domain.booking.BookingOrder;
import trip.domain.booking.BookingQuote;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import java.util.List;

/**
 * 网页所需的会话视图。将会话快照展开为消息、行程、餐厅和预订面板的数据。
 */
@Value
public class SessionView {
    private String id;
    private String title;
    private double updatedAt;

    /**
     * 页面发起修改时应携带的会话版本。
     */
    private long version;
    private List<ChatSession.Message> messages;

    /**
     * 最近关联的报价，审批完成后仍可用于展示。
     */
    private BookingQuote quote;
    private Trip trip;
    private TripEvaluation plan;
    private TicketAvailability ticket;
    private BookingOrder order;

    /**
     * 仍待用户决定的报价。确认或取消后此字段清空。
     */
    private BookingQuote pending;
    private List<Restaurant> restaurants;

    /**
     * 从同一次读取的会话及其快照组装页面，避免混用不同版本的面板数据。
     */
    static SessionView of(ChatSession session) {
        State state = session.getSnapshot().getState();
        return new SessionView(session.getId(), session.getTitle(), session.getUpdatedAt(), session.getVersion(),
                session.getMessages(), session.getQuote(), state.getTrip(), state.getPlan(), state.getTicket(),
                state.getOrder(), session.getSnapshot().getPending(), state.getRestaurants());
    }
}
