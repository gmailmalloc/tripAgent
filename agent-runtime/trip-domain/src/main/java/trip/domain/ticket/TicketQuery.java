package trip.domain.ticket;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Text;
import trip.domain.trip.Trip;

import java.beans.ConstructorProperties;
import java.time.LocalDate;

/**
 * 查票的四个业务维度。仅由已登记的行程条件构造，模型不能另行指定人数或价格。
 */
@Value
public class TicketQuery {
    private String product;
    private LocalDate date;
    private String session;
    private int qty;

    @ConstructorProperties({"product", "date", "session", "qty"})
    public TicketQuery(String product, LocalDate date, String session, int qty) {
        if (Text.isBlank(product) || date == null || session == null || qty < 1) {
            throw new BizException("查票需要正确的产品、日期、场次和人数。");
        }
        validateSession(date, session);
        this.product = product;
        this.date = date;
        this.session = session;
        this.qty = qty;
    }

    /**
     * 限制可查询的日期范围和场次格式，场次可为全天或具体时分。
     */
    private static void validateSession(LocalDate date, String session) {
        if (date.getYear() < 1 || date.getYear() > 9999 ||
                !(Trip.ALL_DAY.equals(session) || session.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))) {
            throw new BizException("模拟供应商不支持这组查询");
        }
    }

    /**
     * 从当前行程派生门票产品、实际游览日、场次与人数，供票务网关查询。
     */
    public static TicketQuery from(Trip trip) {
        if (trip.getQty() == null) throw new BizException("查询门票需要目的地、具体日期、天数和人数。");
        return new TicketQuery(trip.getProduct(), trip.getDate(), trip.getSession(), trip.getQty());
    }
}
