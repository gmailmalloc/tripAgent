package trip.domain.ticket;

import lombok.Value;
import trip.domain.trip.Trip;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 一次查票的回执。保留原查询条件，便于行程调整后检查能否继续使用。
 */
@Value
public class TicketAvailability {
    private String product;
    private LocalDate date;
    private String session;
    private int qty;

    /**
     * 查询时的余量是否足以满足本次人数。
     */
    private boolean available;
    private int unitCny;

    /**
     * 是否已经预订。试算后的报价流程只接受尚未预订的查询结果。
     */
    private boolean reserved;

    /**
     * 按产品、日期、场次和人数核对行程，任何一项变化都需要重新查票。
     */
    public boolean matches(Trip trip) {
        return Objects.equals(product, trip.getProduct()) && Objects.equals(date, trip.getDate())
                && Objects.equals(session, trip.getSession()) && Objects.equals(qty, trip.getQty());
    }

    /**
     * 还原原查询条件，供报价和确认阶段按模拟库存重新核验。
     */
    public TicketQuery getQuery() { return new TicketQuery(product, date, session, qty); }
}
