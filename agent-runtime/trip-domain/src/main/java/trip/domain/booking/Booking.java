package trip.domain.booking;

import lombok.Getter;
import trip.BizException;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;

import java.time.Instant;

/**
 * 预订聚合根。创建报价后等待用户明确决定，同一报价只允许一次确认或取消。
 */
@Getter
public final class Booking {
    /**
     * 发起预订时冻结的行程版本、房票金额和有效期，审批后仍保留用于核对。
     */
    private final BookingQuote quote;

    /**
     * 尚未审批时为空。确认和取消都会生成最终处理记录。
     */
    private final BookingOrder order;

    private Booking(BookingQuote quote, BookingOrder order) {
        if (quote == null || quote.getQuoteId() == null || order != null && !matchesOrder(quote, order))
            throw new BizException(409, "报价与订单不匹配。");
        this.quote = quote;
        this.order = order;
    }

    /**
     * 核对订单和报价编号。确认金额应等于报价，取消记录的金额应为零。
     */
    private static boolean matchesOrder(BookingQuote quote, BookingOrder order) {
        return quote.getQuoteId().equals(order.getQuoteId()) && order.getStatus() != null
                && order.getTotalCny() == (BookingOrder.locked(order) ? quote.getTotalCny() : 0);
    }

    /**
     * 排除已确认订单和待处理报价后，按当前行程和试算创建新的待确认预订。
     */
    public static Booking open(TravelPolicy policy, Trip trip, TripEvaluation plan, TicketAvailability ticket,
                               BookingOrder previous, BookingQuote pending) {
        if (BookingOrder.locked(previous) || pending != null) throw new BizException(409, "已有订单或待确认的报价。");
        return new Booking(BookingService.freeze(policy, trip, plan, ticket), null);
    }

    /**
     * 从报价和可选订单还原预订，构造时核对两者是否匹配。
     */
    public static Booking restore(BookingQuote quote, BookingOrder order) { return new Booking(quote, order); }

    public String getQuoteId() { return quote.getQuoteId(); }
    public BookingQuote getPending() { return order == null ? quote : null; }

    /**
     * 待审批和已确认都会锁定行程，只有取消后才能重新调整。
     */
    public boolean isTripLocked() { return order == null || BookingOrder.locked(order); }

    /**
     * 预订只有一次状态推进，待确认为版本 0，处理后为版本 1。
     */
    public long getVersion() { return order == null ? 0 : 1; }

    /**
     * 先确认决定指向当前未处理的报价。取消可直接完成，确认则须检查有效期并复核房票条件。
     */
    public Booking decide(TravelPolicy policy, Trip trip, TripEvaluation plan, TicketAvailability ticket, BookingDecision decision) {
        requirePendingQuote(decision);
        if (!decision.isApproved()) return new Booking(quote, new BookingOrder(getQuoteId(), OrderStatus.DECLINED, 0));

        /*
         * 过期报价仍可取消，只有确认才校验有效期及最新房票条件。
         */
        if (Instant.now().getEpochSecond() >= quote.getExpiresAt())
            throw new BizException(409, "报价已过期，请取消后重新获取。");
        BookingService.verify(policy, trip, plan, ticket, quote);
        return new Booking(quote, new BookingOrder(getQuoteId(), OrderStatus.CONFIRMED, quote.getTotalCny()));
    }

    /**
     * 按报价编号和当前审批状态拦截过时或重复的决定。
     */
    private void requirePendingQuote(BookingDecision decision) {
        if (decision == null || order != null || !getQuoteId().equals(decision.getQuoteId()))
            throw new BizException(409, "报价已变更或已处理。");
    }
}
