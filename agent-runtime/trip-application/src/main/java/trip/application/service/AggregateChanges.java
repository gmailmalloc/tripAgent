package trip.application.service;

import trip.BizException;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingRepository;
import trip.domain.booking.BookingService;
import trip.domain.conversation.ChatSession;
import trip.domain.conversation.ChatSessionRepository;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.TripPlan;
import trip.domain.trip.TripRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 一次本地事务的写入记录。统一检查单独调用仓储和整轮提交两种路径。
 */
public final class AggregateChanges {
    private final TravelPolicy policy;

    public AggregateChanges(TravelPolicy policy) { this.policy = policy; }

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

    public void sessionSaved(String id, ChatSession before) {
        if (!previous.containsKey(id)) previous.put(id, before);
        owners.add(id);
    }

    public void tripUpdated(String sessionId, String tripId, boolean itineraryChanged) {
        owners.add(sessionId);
        changedTrips.add(tripId);
        /*
         * 饭店推荐更新也会使检查点失效，但不改变已确认的房票订单。
         */
        if (itineraryChanged) changedItineraries.add(tripId);
    }

    public void bookingUpdated(String sessionId, String quoteId) {
        owners.add(sessionId);
        changedBookings.add(quoteId);
    }

    /**
     * 所有写入就绪后再检查，允许同一事务先写引用、再创建被引用的聚合。
     */
    public void finish(ChatSessionRepository sessions, TripRepository trips, BookingRepository bookings) {
        for (String id : owners) {
            ChatSession current = sessions.find(id);
            /*
             * 会话已整体删除时，跳过后续关联校验。
             */
            if (current == null) continue;
            ChatSession before = previous.getOrDefault(id, current);
            protectLockedBooking(before, current, bookings);
            verifyNewQuote(before, current, trips, bookings);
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
     * 会话首次关联或切换报价时，核对新预订与行程、票务和金额是否一致。
     */
    private void verifyNewQuote(ChatSession before, ChatSession current, TripRepository trips, BookingRepository bookings) {
        String quoteId = current.getQuoteId();
        if (quoteId == null || before != null && quoteId.equals(before.getQuoteId())) return;
        Booking booking = bookings.find(quoteId);
        TripPlan plan = current.getTripId() == null ? null : trips.find(current.getTripId());
        BookingService.verifyAssociation(policy, booking, plan);
    }

    /**
     * 关联聚合独立更新时使旧检查点失效，联合提交只推进一次会话版本。
     */
    private void advanceIndependentChange(String id, ChatSession current, ChatSessionRepository sessions) {
        if (previous.containsKey(id)) return;
        if (changedTrips.contains(current.getTripId()) || changedBookings.contains(current.getQuoteId())) {
            sessions.save(current.withHeader(id, current.getTitle(), Math.incrementExact(current.getVersion()),
                    current.getUpdatedAt()), current.getVersion());
        }
    }
}
