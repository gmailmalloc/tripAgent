package trip.domain.hotel;

import lombok.Value;

/**
 * 模拟全员住宿套餐，按晚计费，无房型、分房和周末附加费。
 */
@Value
public class HotelOffer {
    private String hotel;
    private HotelTier hotelTier;

    /**
     * 全员住一晚的套餐价，单位为元。
     */
    private int nightlyCny;

    /**
     * 按住宿晚数计算的整段费用，试算时无需再乘人数。
     */
    private int hotelCny;
}
