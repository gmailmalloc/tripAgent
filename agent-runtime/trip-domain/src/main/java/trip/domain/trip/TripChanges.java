package trip.domain.trip;

import lombok.Value;
import java.time.LocalDate;

/**
 * null 表示沿用上轮条件。预算仅计算全员酒店和门票。
 */
@Value
public class TripChanges {
    /**
     * 切换已有目的地会使原日程失效，旧城市的门票也不再自动沿用。
     */
    private String destination;
    private LocalDate startDate;
    private Integer days;
    private Integer qty;
    private Integer budget;
    private String ticketName;

    /**
     * 要调整的游览日序号。例如三天两晚行程的第二天填 2。
     */
    private Integer ticketDay;
}
