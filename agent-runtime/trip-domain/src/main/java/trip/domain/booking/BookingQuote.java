package trip.domain.booking;

import lombok.Value;
import java.time.LocalDate;

/**
 * 等待用户审批的房票报价快照，固定行程、游览日期、人数及价格，便于确认时逐项复核。
 */
@Value
public class BookingQuote {
    /**
     * 本次报价的唯一编号，重新报价会生成新编号。
     */
    private String quoteId;

    /**
     * 报价失效的 Unix 时间戳，单位为秒。到达该时刻后只能取消。
     */
    private long expiresAt;
    private String tripId;

    /**
     * 生成报价时的行程业务版本，独立于预订自身的审批版本。
     */
    private int version;
    private String destination;
    private LocalDate checkIn;
    private int nights;
    private int qty;
    private String hotel;
    private String product;

    /**
     * 门票实际游览日，可能与入住日不同。
     */
    private LocalDate date;
    private int hotelCny;
    private int ticketCny;

    /**
     * 采纳试算时的全员房票总额，确认时不接收客户端重新指定的金额。
     */
    private int totalCny;
}
