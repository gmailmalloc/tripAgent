package trip.domain.booking;

import trip.BizException;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import trip.domain.trip.TripPlan;

import java.time.Instant;
import java.util.UUID;

/**
 * 报价与确认复用同一份房票证据。模型不能选择成交金额。
 */
public final class BookingService {
    private BookingService() {}

    /**
     * 为新报价分配唯一编号和到期时间，再根据当前方案生成报价快照。
     */
    static BookingQuote freeze(TravelPolicy policy, Trip t, TripEvaluation plan, TicketAvailability ticket) {
        return validated(policy, t, plan, ticket, UUID.randomUUID().toString(), Instant.now().getEpochSecond() + policy.getQuoteSeconds());
    }

    /**
     * 先核对试算，有门票时再核实余票。创建和复核报价共用这套规则。
     */
    private static BookingQuote validated(TravelPolicy policy, Trip trip, TripEvaluation plan,
                                          TicketAvailability ticket, String id, long expiry) {
        requireBookablePlan(policy, trip, plan);
        if (trip.getTicketName() != null) requireAvailableTicket(policy, trip, ticket);
        return new BookingQuote(id, expiry, trip.getTripId(), trip.getVersion(), trip.getDestination(), trip.getStartDate(),
                trip.getNights(), trip.getQty(), plan.getHotel(), trip.getProduct(), trip.getDate(),
                plan.getHotelCny(), plan.getTicketCny(), plan.getTotalCny());
    }

    /**
     * 要求行程日期明确、金额为正且未超预算。通过 {@link TripEvaluationService#evaluate} 按原住宿档次复算后再比对。
     */
    private static void requireBookablePlan(TravelPolicy policy, Trip trip, TripEvaluation plan) {
        if (trip == null || plan == null || trip.getStartDate() == null || trip.getTripId() == null
                || !plan.isFeasible() || plan.getTotalCny() <= 0
                || !plan.equals(TripEvaluationService.evaluate(policy, trip, plan.getHotelTier())))
            throw new BizException("请先生成日期明确、预算内且有可预订项目的方案。");
    }

    /**
     * 检查查询条件、可售状态和预订标记，再按模拟规则重查并比较完整回执。
     */
    private static void requireAvailableTicket(TravelPolicy policy, Trip trip, TicketAvailability ticket) {
        if (ticket == null || !ticket.matches(trip) || !ticket.isAvailable()
                || ticket.isReserved() || !ticket.equals(policy.check(ticket.getQuery())))
            throw new BizException("请先核实本次行程的余票。");
    }

    /**
     * 沿用原编号和到期时间重建报价，逐项比对以识别行程或价格变化，同时避免延长有效期。
     */
    static void verify(TravelPolicy policy, Trip t, TripEvaluation plan, TicketAvailability ticket, BookingQuote original) {
        if (!original.equals(validated(policy, t, plan, ticket, original.getQuoteId(), original.getExpiresAt())))
            throw new BizException(409, "报价不属于当前方案，请重新报价。");
    }

    /**
     * 会话关联一份新报价时，检查这份预订是否确实来自同一个行程方案。
     */
    public static void verifyAssociation(TravelPolicy policy, Booking booking, TripPlan plan) {
        if (plan == null || booking == null) throw new BizException(409, "缺少预订关联。");
        verify(policy, plan.getTrip(), plan.getPlan(), plan.getTicket(), booking.getQuote());
    }
}
