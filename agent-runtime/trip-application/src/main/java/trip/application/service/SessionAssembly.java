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
import trip.domain.trip.TripRepository.StoredTrip;
import trip.domain.trip.TripRepository;

import java.sql.SQLException;
import java.time.Instant;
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

    /**
     * 三个聚合需要来自同一读取时刻。单纯加载会话不进入写事务或登记聚合变更。
     */
    protected abstract <T> T readSnapshot(Work<T> work) throws SQLException;

    @Override
    public ChatSession get(String id) throws SQLException {
        return readSnapshot((sessions, trips, bookings) -> load(id, sessions, trips, bookings));
    }

    /**
     * 按会话中的引用加载行程和预订。若已关联的记录找不到，立即中止以免残缺快照覆盖已有数据。
     */
    private ChatSession load(String id, ChatSessionRepository sessions, TripRepository trips, BookingRepository bookings) {
        trip.domain.conversation.ChatSession root = sessions.find(id);
        if (root == null) throw new BizException(404, "对话不存在。");
        StoredTrip trip = root.getTripId() == null ? null : trips.load(root.getTripId());
        Booking booking = root.getQuoteId() == null ? null : bookings.find(root.getQuoteId());
        if ((root.getTripId() != null && trip == null) || (root.getQuoteId() != null && booking == null))
            throw new BizException(409, "行程或预订记录缺失，不能继续写入。");
        return assemble(root, trip, booking);
    }

    /**
     * 将三个聚合组装为对话快照，另存各自的仓储版本供提交时比对。
     */
    private ChatSession assemble(trip.domain.conversation.ChatSession root, StoredTrip stored, Booking booking) {
        Trip trip = stored == null ? Trip.empty() : stored.getTrip();
        BookingOrder order = booking == null ? null : booking.getOrder();
        AgentSnapshot.State state = AgentSnapshot.State.from(trip, order, ChatSession.history(root), ChatSession.summary(root));
        AgentSnapshot snapshot = new AgentSnapshot(state, booking == null ? null : booking.getPending());
        return ChatSession.from(root, snapshot, booking == null ? null : booking.getQuote(),
                stored == null ? -1 : stored.getStorageVersion(), booking == null ? -1 : booking.getVersion());
    }

    @Override
    public void delete(String id, long version) throws SQLException {
        transactional((sessions, trips, bookings) -> {
            sessions.delete(id, version);
            return null;
        });
    }

    /**
     * 在事务外重建完整聚合。只有问答与本轮实际改变的业务状态需要原子提交。
     * 读写期间不调用模型和外部供应商，失败时不能留下单独成功的消息或订单。
     */
    @Override
    public ChatSession commit(ChatSession next) throws SQLException {
        Trip trip = next.getSnapshot().getState().restoreTrip();
        Booking booking = reservation(next);
        return transactional((sessions, trips, bookings) -> {
            trip.domain.conversation.ChatSession prior = requireCurrent(sessions, next);
            if (!trip.equals(Trip.empty())) saveTrip(next, trip, prior.getTripId(), trips);
            if (booking != null) saveBooking(next, booking, prior.getQuoteId(), bookings);
            String quoteId = booking == null ? null : booking.getQuoteId();
            sessions.save(next.conversation(trip.getTripId(), quoteId), prior.getVersion());
            return load(next.getId(), sessions, trips, bookings);
        });
    }

    private trip.domain.conversation.ChatSession requireCurrent(ChatSessionRepository sessions, ChatSession next) {
        trip.domain.conversation.ChatSession prior = sessions.find(next.getId());
        if (prior == null || prior.getVersion() != next.getVersion() - 1)
            throw new BizException(409, "对话已变更，请刷新后重试。");
        return prior;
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
     * 只改偏好、查询已有信息或确认原报价时，行程仓储版本保持不变。
     */
    private void saveTrip(ChatSession dto, Trip trip, String previousId, TripRepository trips) {
        if (previousId == null || !previousId.equals(trip.getTripId())) {
            trips.save(dto.getId(), trip, -1);
            return;
        }
        StoredTrip stored = trips.load(previousId);
        if (stored == null || stored.getStorageVersion() != dto.getTripStorageVersion())
            throw new BizException(409, "行程已变更，请刷新后重试。");
        if (!trip.equals(stored.getTrip())) trips.save(dto.getId(), trip, stored.getStorageVersion());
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
