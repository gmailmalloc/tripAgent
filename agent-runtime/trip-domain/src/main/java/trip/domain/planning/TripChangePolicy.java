package trip.domain.planning;

import lombok.Value;
import trip.BizException;
import trip.domain.hotel.HotelTier;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

/**
 * 本轮的条件变更许可。原票不足、目标一致和首选超预算均由行程事实判定，
 * 与模型选择的工具、路由和用户的自然语言表达无关。
 */
@Value
public class TripChangePolicy {
    /**
     * 明确指定的首选优先，否则沿用本轮开始前的住宿档次，模型省略首选也不能绕过预算门槛。
     */
    private HotelTier firstChoice;
    private HotelTier alternativeTier;

    /**
     * 换票许可绑定原票和唯一备选，不能在换票后继续沿用同一授权。
     */
    private String originalTicket;
    private String alternativeTicket;

    /**
     * 备选不能作为首选直接采用。工具必须先取得原票回执，再单独调用替换操作。
     */
    public void verifyInitialChoice(Trip previous, Trip candidate) {
        if (alternativeTicket != null && alternativeTicket.equals(candidate.getTicketName())
                && !alternativeTicket.equals(previous.getTicketName()))
            throw BizException.clarification("请先确认原票是否有余量。");
    }

    public Trip replaceTicket(Trip current, String selected, TicketAvailability receipt) {
        if (!canReplaceTicket(current, receipt) || !alternativeTicket.equals(selected))
            throw new BizException("只有确认无票后才能改选用户授权的替代景点。");
        return current.update(new TripChanges(null, null, null, null, null, selected, null));
    }

    public boolean canReplaceTicket(Trip trip, TicketAvailability current) {
        return alternativeTicket != null && originalTicket != null && originalTicket.equals(trip.getTicketName())
                && !originalTicket.equals(alternativeTicket) && current != null && current.matches(trip)
                && !current.isAvailable() && !current.isReserved();
    }

    /**
     * 返回拒绝原因供执行器和验收器共用。首选与备选均未指定时可以先试算已查询的套餐。
     */
    public String hotelRejection(Trip trip, HotelTier tier) {
        TripEvaluation plan = trip.getPlan();
        HotelTier preferred = firstChoice;
        if (preferred == null && plan != null) preferred = plan.getHotelTier();
        if (preferred == null || preferred == tier) return null;
        if (tier != alternativeTier) return "未授权变更酒店档次。";
        if (plan != null && plan.getHotelTier() == tier) return null;
        if (plan == null || plan.getHotelTier() != preferred) return "请先试算用户指定的酒店档次。";
        return plan.isFeasible() ? "首选方案已满足预算，请保留指定档次。" : null;
    }
}
