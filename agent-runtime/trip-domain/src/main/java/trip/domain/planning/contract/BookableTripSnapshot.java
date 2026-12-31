package trip.domain.planning.contract;

import lombok.Value;

import java.time.LocalDate;

/**
 * 旅行规划向预订发布的只读契约。只包含冻结报价及确认时必须逐项比对的事实。
 * 库存、档次选择和计价策略由规划上下文核验，推荐及会话记忆不进入契约。
 */
@Value
public class BookableTripSnapshot {
    private String tripId;
    private int tripVersion;
    private String destination;
    private LocalDate checkIn;
    private int nights;
    private int travelers;
    private String hotel;
    private String ticketProduct;
    private LocalDate ticketDate;
    private int hotelCny;
    private int ticketCny;
    private int totalCny;
}
