package trip.domain.booking;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.ToString;
import lombok.Value;

import java.beans.ConstructorProperties;

/**
 * 一次模拟报价的最终处理结果，记录对应报价、用户决定以及确认金额。
 */
@Value
public class BookingOrder {
    private String quoteId;
    private OrderStatus status;

    /**
     * 确认时沿用报价总额，取消时记为零。
     */
    private int totalCny;

    /**
     * 仅由本次领域审批产生，绑定完整报价。历史订单不携带再次写入的权限。
     * 不参与序列化、日志或值比较。
     */
    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private transient BookingQuote decidedAgainst;

    @ConstructorProperties({"quoteId", "status", "totalCny"})
    public BookingOrder(String quoteId, OrderStatus status, int totalCny) {
        this(quoteId, status, totalCny, null);
    }

    private BookingOrder(String quoteId, OrderStatus status, int totalCny, BookingQuote decidedAgainst) {
        this.quoteId = quoteId;
        this.status = status;
        this.totalCny = totalCny;
        this.decidedAgainst = decidedAgainst;
    }

    static BookingOrder decided(BookingQuote quote, boolean approved) {
        return new BookingOrder(quote.getQuoteId(), approved ? OrderStatus.CONFIRMED : OrderStatus.DECLINED,
                approved ? quote.getTotalCny() : 0, quote);
    }

    boolean wasDecidedFor(BookingQuote quote) {
        return quote.equals(decidedAgainst);
    }

    /**
     * 只有已确认的订单继续锁定行程，待确认报价的锁定由 {@link Booking} 单独判断。
     */
    public static boolean locked(BookingOrder order) {
        return order != null && order.status == OrderStatus.CONFIRMED;
    }
}
