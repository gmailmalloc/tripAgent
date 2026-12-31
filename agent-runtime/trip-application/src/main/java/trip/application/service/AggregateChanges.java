package trip.application.service;

import trip.BizException;
import trip.application.port.AggregateUnitOfWork;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingRepository;
import trip.domain.booking.BookingOrder;
import trip.domain.conversation.ChatSession;
import trip.domain.conversation.ChatSessionRepository;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Trip;
import trip.domain.trip.TripRepository;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 应用层对一次写事务统一登记变更。三个底层仓储只读写各自的聚合，不回调其他仓储。
 * 整轮提交和独立写入经过同一组一致性检查，每次执行单独创建记录。
 */
public final class AggregateChanges {
    private final TravelPolicy policy;

    private AggregateChanges(TravelPolicy policy) { this.policy = policy; }

    /**
     * 事务由基础设施提供。回调结束后先校验实际写入的关联，再将控制权交还给事务提交方。
     */
    public static <T> T execute(TravelPolicy policy, AggregateUnitOfWork.Work<T> work,
                                ChatSessionRepository sessions, TripRepository trips,
                                BookingRepository bookings) throws SQLException {
        AggregateChanges changes = new AggregateChanges(policy);
        T result = work.apply(changes.trackSessions(sessions), changes.trackTrips(trips), changes.trackBookings(bookings));
        changes.finish(sessions, trips, bookings);
        return result;
    }

    /**
     * 每个会话首次写入前的状态。即使同一事务内重复保存，也以最初状态为准。
     */
    private final Map<String, ChatSession> previous = new HashMap<>();

    /**
     * 本事务涉及的会话编号，用于提交前逐一核对引用。
     */
    private final Set<String> owners = new HashSet<>();

    /**
     * 行程聚合的任意改动，包括只刷新饭店推荐。
     */
    private final Set<String> changedTrips = new HashSet<>();

    /**
     * 仅记录日程、试算或票务变化，用于判断原预订锁定的方案是否被改动。
     */
    private final Set<String> changedItineraries = new HashSet<>();

    /**
     * 预订发生变化的报价编号，供判断关联会话是否也要推进版本。
     */
    private final Set<String> changedBookings = new HashSet<>();

    /**
     * 仅捕获本事务第一次修改前的会话引用，供提交前保护原预订。
     */
    private ChatSessionRepository trackSessions(ChatSessionRepository storage) {
        return new ChatSessionRepository() {
            @Override
            public ChatSession find(String id) { return storage.find(id); }

            @Override
            public void save(ChatSession session, long expectedVersion) {
                String id = session.getId();
                ChatSession before = expectedVersion == -1 ? null : storage.find(id);
                storage.save(session, expectedVersion);
                if (!previous.containsKey(id)) previous.put(id, before);
                owners.add(id);
            }

            @Override
            public void delete(String id, long expectedVersion) { storage.delete(id, expectedVersion); }
        };
    }

    /**
     * 首次插入的行程尚未被会话引用。更新时区分影响房票的修改和仅刷新饭店推荐的修改。
     */
    private TripRepository trackTrips(TripRepository storage) {
        return new TripRepository() {
            @Override
            public StoredTrip load(String tripId) { return storage.load(tripId); }

            @Override
            public void save(String sessionId, Trip trip, long expectedVersion) {
                Trip before = expectedVersion == -1 ? null : storage.find(trip.getTripId());
                storage.save(sessionId, trip, expectedVersion);
                if (before == null) return;
                owners.add(sessionId);
                changedTrips.add(trip.getTripId());
                if (!trip.sameItinerary(before)) changedItineraries.add(trip.getTripId());
            }

            @Override
            public void delete(String id, long expectedVersion) { storage.delete(id, expectedVersion); }
        };
    }

    /**
     * 独立审批仅在成功写入后登记，失效请求不会推进会话版本。
     */
    private BookingRepository trackBookings(BookingRepository storage) {
        return new BookingRepository() {
            @Override
            public Booking find(String quoteId) { return storage.find(quoteId); }

            @Override
            public void save(String sessionId, Booking booking, long expectedVersion) {
                storage.save(sessionId, booking, expectedVersion);
                if (expectedVersion == -1) return;
                owners.add(sessionId);
                changedBookings.add(booking.getQuoteId());
            }

            @Override
            public void delete(String id, long expectedVersion) { storage.delete(id, expectedVersion); }
        };
    }

    /**
     * 所有写入就绪后再检查，允许同一事务先写引用、再创建被引用的聚合。
     */
    private void finish(ChatSessionRepository sessions, TripRepository trips, BookingRepository bookings) {
        for (String id : owners) {
            ChatSession current = sessions.find(id);
            /*
             * 会话已整体删除时，跳过后续关联校验。
             */
            if (current == null) continue;
            ChatSession before = previous.getOrDefault(id, current);
            protectLockedBooking(before, current, bookings);
            verifyBookingChange(before, current, trips, bookings);
            advanceIndependentChange(id, current, sessions);
        }
    }

    /**
     * 换行程、换报价或修改已报价行程时，检查旧预订是否仍锁定方案。
     */
    private void protectLockedBooking(ChatSession before, ChatSession current, BookingRepository bookings) {
        if (before == null || before.getQuoteId() == null) return;
        boolean changed = changedItineraries.contains(before.getTripId())
                || !Objects.equals(before.getTripId(), current.getTripId())
                || !before.getQuoteId().equals(current.getQuoteId());
        if (!changed) return;
        Booking booking = bookings.find(before.getQuoteId());
        if (booking == null || booking.isTripLocked())
            throw new BizException(409, "不能覆盖待确认或已生效的预订及其行程。");
    }

    /**
     * 首次关联和确认都要按持久化行程复核，取消旧报价不要求它仍可预订。
     */
    private void verifyBookingChange(ChatSession before, ChatSession current, TripRepository trips, BookingRepository bookings) {
        String quoteId = current.getQuoteId();
        if (quoteId == null) return;
        boolean newReference = before == null || !quoteId.equals(before.getQuoteId());
        if (!newReference && !changedBookings.contains(quoteId)) return;
        Booking booking = bookings.find(quoteId);
        if (!newReference && booking != null && !BookingOrder.locked(booking.getOrder())) return;
        Trip trip = current.getTripId() == null ? null : trips.find(current.getTripId());
        if (trip == null || booking == null) throw new BizException(409, "缺少预订关联。");
        booking.verifyOffer(trip.bookableSnapshot(policy));
    }

    /**
     * 关联聚合独立更新时使旧检查点失效，联合提交只推进一次会话版本。
     */
    private void advanceIndependentChange(String id, ChatSession current, ChatSessionRepository sessions) {
        if (previous.containsKey(id)) return;
        if (changedTrips.contains(current.getTripId()) || changedBookings.contains(current.getQuoteId())) {
            sessions.save(current.linkedStateChanged(), current.getVersion());
        }
    }
}
