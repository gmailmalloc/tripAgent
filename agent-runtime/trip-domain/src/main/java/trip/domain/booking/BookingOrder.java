package trip.domain.booking;

import lombok.Value;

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
     * 只有已确认的订单继续锁定行程，待确认报价的锁定由 {@link Booking} 单独判断。
     */
    public static boolean locked(BookingOrder order) {
        return order != null && order.status == OrderStatus.CONFIRMED;
    }
}
