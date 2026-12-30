package trip.domain.planning;

import lombok.Value;
import trip.domain.hotel.HotelTier;

/**
 * 一次确定性房票试算的结果，可作为下一步规划的反馈或生成报价的依据。
 */
@Value
public class TripEvaluation {
    /**
     * 本次试算依据的行程业务版本。
     */
    private int version;
    private String hotel;
    private HotelTier hotelTier;
    private int hotelCny;
    private int ticketCny;

    /**
     * 全员住宿和门票合计，单位为元，不包含饭店推荐。
     */
    private int totalCny;

    /**
     * 超出用户预算的金额，未指定预算或未超支时为零。
     */
    private int excessCny;

    /**
     * 仅表示预算可行，能否报价还要检查日期、可预订金额及余票。
     */
    private boolean feasible;
}
