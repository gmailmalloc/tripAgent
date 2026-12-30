package trip.application.service;

import trip.BizException;
import trip.application.port.AggregateUnitOfWork;
import trip.application.port.SessionGateway;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ChatSession;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingOrder;
import trip.domain.booking.BookingQuote;
import trip.domain.booking.BookingRepository;
import trip.domain.conversation.ChatSessionRepository;
import trip.domain.trip.Trip;
import trip.domain.trip.TripPlan;
import trip.domain.trip.TripRepository;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;

/**
 * 应用层组合三个聚合的快照。事务只覆盖本地读写，不跨模型或供应商调用。
 */
public abstract class SessionAssembly implements SessionGateway, AggregateUnitOfWork {
    /**
     * 在短事务内创建会话根，行程和预订等到产生业务内容后再写入。
     */
    @Override
    public ChatSession create() throws SQLException {
        return transactional((sessions, trips, bookings) -> {
            trip.domain.conversation.ChatSession root = newConversation();
            sessions.save(root, -1);
            return ChatSession.from(root, AgentSnapshot.empty(), null, -1, -1);
        });
    }

    private trip.domain.conversation.ChatSession newConversation() {
        String id = UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        return trip.domain.conversation.ChatSession.create(id, now.getEpochSecond() + now.getNano() / 1_000_000_000.0);
    }

    @Override
    public ChatSession get(String id) throws SQLException {
        return transactional((sessions, trips, bookings) -> load(id, sessions, trips, bookings));
    }

    /**
     * 按会话中的引用加载行程和预订。若已关联的记录找不到，立即中止以免残缺快照覆盖已有数据。
     */
    private ChatSession load(String id, ChatSessionRepository sessions, TripRepository trips, BookingRepository bookings) {
        trip.domain.conversation.ChatSession root = sessions.find(id);
        if (root == null) throw new BizException(404, "对话不存在。");
        TripPlan trip = root.getTripId() == null ? null : trips.find(root.getTripId());
        Booking booking = root.getQuoteId() == null ? null : bookings.find(root.getQuoteId());
        if ((root.getTripId() != null && trip == null) || (root.getQuoteId() != null && booking == null))
            throw new BizException(409, "行程或预订记录缺失，不能继续写入。");
        return assemble(root, trip, booking);
    }

    /**
     * 将三个聚合组装为对话快照，另存各自的仓储版本供提交时比对。
     */
    private ChatSession assemble(trip.domain.conversation.ChatSession root, TripPlan plan, Booking booking) {
        BookingOrder order = booking == null ? null : booking.getOrder();
        AgentSnapshot.State state = snapshotState(root, plan, order);
        AgentSnapshot snapshot = new AgentSnapshot(state, booking == null ? null : booking.getPending());
        return ChatSession.from(root, snapshot, booking == null ? null : booking.getQuote(),
                plan == null ? -1 : plan.getStorageVersion(), booking == null ? -1 : booking.getVersion());
    }

    private AgentSnapshot.State snapshotState(trip.domain.conversation.ChatSession root, TripPlan plan, BookingOrder order) {
        return new AgentSnapshot.State(plan == null ? Trip.empty() : plan.getTrip(),
                plan == null ? null : plan.getPlan(), plan == null ? null : plan.getTicket(),
                order, ChatSession.history(root), ChatSession.summary(root),
                plan == null ? Collections.emptyList() : plan.getRestaurants());
    }

    @Override
    public void delete(String id, long version) throws SQLException {
        transactional((sessions, trips, bookings) -> {
            sessions.delete(id, version);
            return null;
        });
    }

    /**
     * 在同一事务中写入并重新读取，确保返回的是实际保存后的版本。
     */
    @Override
    public ChatSession commit(ChatSession next) throws SQLException {
        return transactional((sessions, trips, bookings) -> {
            persist(next, sessions, trips, bookings);
            return load(next.getId(), sessions, trips, bookings);
        });
    }

    /**
     * 未填写行程且没有推荐结果时，跳过空行程的持久化。
     */
    private static TripPlan itinerary(ChatSession dto) {
        AgentSnapshot.State state = dto.getSnapshot().getState();
        Trip trip = state.getTrip();
        if (trip.getVersion() == 0 && trip.equals(Trip.empty()) &&
                trip.getSchedule().isEmpty() && state.getPlan() == null && state.getTicket() == null && state.getRestaurants().isEmpty())
            return null;
        return new TripPlan(trip, state.getPlan(), state.getTicket(), state.getRestaurants(), dto.getTripStorageVersion());
    }

    /**
     * 从待确认报价或订单还原预订聚合。两者都不存在时不创建预订。
     */
    private static Booking reservation(ChatSession dto) {
        BookingQuote pending = dto.getSnapshot().getPending();
        BookingOrder order = dto.getSnapshot().getState().getOrder();
        if (pending != null) return Booking.restore(pending, null);
        if (order == null) return null;
        return Booking.restore(dto.getQuote(), order);
    }

    /**
     * 先校验上一版会话，再保存会话引用及发生变化的行程和预订。
     * 关联一致性由事务结束前的 {@link AggregateChanges#finish} 统一检查。
     */
    private void persist(ChatSession dto, ChatSessionRepository sessions, TripRepository trips,
                         BookingRepository bookings) {
        TripPlan plan = itinerary(dto);
        Booking booking = reservation(dto);
        String tripKey = plan == null ? null : plan.getTrip().getTripId();
        String quoteId = booking == null ? null : booking.getQuoteId();
        trip.domain.conversation.ChatSession prior = sessions.find(dto.getId());
        if (prior == null || prior.getVersion() != dto.getVersion() - 1)
            throw new BizException(409, "对话已变更，请刷新后重试。");

        sessions.save(dto.conversation(tripKey, quoteId), dto.getVersion() - 1);
        if (plan != null) saveTrip(dto, plan, prior.getTripId(), trips);
        if (booking != null) saveBooking(dto, booking, prior.getQuoteId(), bookings);
    }

    /**
     * 同一行程按仓储版本做乐观锁检查，内容未变时跳过写入。
     */
    private void saveTrip(ChatSession dto, TripPlan plan, String previousId, TripRepository trips) {
        String tripId = plan.getTrip().getTripId();
        boolean sameTrip = tripId.equals(previousId);
        TripPlan existing = sameTrip ? trips.find(tripId) : null;
        if (sameTrip && (existing == null || existing.getStorageVersion() != dto.getTripStorageVersion()))
            throw new BizException(409, "行程已变更，请刷新后重试。");
        if (!plan.sameContent(existing))
            trips.save(dto.getId(), plan, sameTrip ? dto.getTripStorageVersion() : -1);
    }

    /**
     * 新报价独立插入，已有报价仅允许基于原版本保存对应的审批结果。
     */
    private void saveBooking(ChatSession dto, Booking booking, String previousId, BookingRepository bookings) {
        String quoteId = booking.getQuoteId();
        if (!quoteId.equals(previousId)) {
            bookings.save(dto.getId(), booking, -1);
            return;
        }
        Booking original = bookings.find(quoteId);
        if (original == null || original.getVersion() != dto.getBookingStorageVersion()
                || !Objects.equals(original.getQuote(), booking.getQuote()))
            throw new BizException(409, "报价已变更，请刷新后再操作。");
        if (original.getVersion() != booking.getVersion())
            bookings.save(dto.getId(), booking, original.getVersion());
    }
}
