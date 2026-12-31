package trip.domain.booking;

import lombok.Getter;
import trip.BizException;
import trip.domain.planning.contract.BookableTripSnapshot;

import java.time.Instant;
import java.util.function.Supplier;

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
    public static Booking open(BookableTripSnapshot offer, int quoteSeconds,
                               BookingOrder previous, BookingQuote pending) {
        if (locked(pending, previous)) throw new BizException(409, "已有订单或待确认的报价。");
        return new Booking(BookingService.freeze(offer, quoteSeconds), null);
    }

    public static boolean locked(BookingQuote pending, BookingOrder order) {
        return pending != null || BookingOrder.locked(order);
    }

    /**
     * 已锁定的预订禁止更换房票方案，单独刷新推荐不触发此操作。
     */
    public static void requireEditable(BookingQuote pending, BookingOrder order) {
        if (locked(pending, order)) throw new BizException("当前预订锁定了行程。");
    }

    /**
     * 关联到会话的报价必须与该行程的可预订快照完全一致。
     */
    public void verifyOffer(BookableTripSnapshot current) {
        BookingService.verify(quote, current);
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
    public boolean isTripLocked() { return locked(getPending(), order); }

    /**
     * 预订只有一次状态推进，待确认为版本 0，处理后为版本 1。
     */
    public long getVersion() { return order == null ? 0 : 1; }

    /**
     * 先确认决定指向当前未处理的报价。取消可直接完成，确认则须检查有效期并复核房票条件。
     */
    public Booking decide(BookingDecision decision, Supplier<BookableTripSnapshot> currentOffer) {
        requirePendingQuote(decision);
        if (!decision.isApproved()) return new Booking(quote, BookingOrder.decided(quote, false));

        /*
         * 过期报价仍可取消，只有确认才校验有效期及最新房票条件。
         */
        requireValidTime();
        verifyOffer(currentOffer.get());
        return new Booking(quote, BookingOrder.decided(quote, true));
    }

    /**
     * 仅允许本次审批结果覆盖同一份待处理报价。重建旧订单只用于读取和展示。
     */
    public void requireTransitionFrom(Booking current) {
        if (current == null || current.getPending() == null || order == null
                || !quote.equals(current.getPending()) || !order.wasDecidedFor(quote))
            throw new BizException(409, "请通过当前报价的确认或取消入口处理。");
        if (BookingOrder.locked(order)) requireValidTime();
    }

    private void requireValidTime() {
        if (Instant.now().getEpochSecond() >= quote.getExpiresAt())
            throw new BizException(409, "报价已过期，请取消后重新获取。");
    }

    /**
     * 按报价编号和当前审批状态拦截过时或重复的决定。
     */
    private void requirePendingQuote(BookingDecision decision) {
        if (decision == null || order != null || !getQuoteId().equals(decision.getQuoteId()))
            throw new BizException(409, "报价已变更或已处理。");
    }
}
