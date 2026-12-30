package trip.domain.planning;

import trip.BizException;
import trip.domain.hotel.HotelOffer;
import trip.domain.hotel.HotelTier;
import trip.domain.trip.Trip;

/**
 * 只计算指定方案，超预算时由 Agent 在用户授权内决定下一步。
 */
public final class TripEvaluationService {
    private TripEvaluationService() {}

    /**
     * 按指定住宿档次和购票人数分别计算费用，再与全员预算比较。
     * 即使超支也返回差额，让模型在获准的范围内选择下一次试算。
     */
    public static TripEvaluation evaluate(TravelPolicy policy, Trip trip, HotelTier tier) {
        validateInputs(trip, tier);
        HotelOffer stay = trip.getNights() == 0 ? null : policy.offer(trip, tier);
        int hotel = stay == null ? 0 : stay.getHotelCny();
        int tickets = ticketCost(policy, trip);
        int total = Math.addExact(hotel, tickets);
        int excess = trip.getBudget() == null ? 0 : Math.max(0, total - trip.getBudget());
        return new TripEvaluation(trip.getVersion(), stay == null ? null : stay.getHotel(),
                stay == null ? null : tier, hotel, tickets, total, excess, excess == 0);
    }

    /**
     * 需有目的地、人数和日程才能试算。当天往返时无需住宿档次。
     */
    private static void validateInputs(Trip trip, HotelTier tier) {
        if (trip.getQty() == null || trip.getSchedule().isEmpty() || trip.getDestination() == null)
            throw new BizException("试算需要目的地、人数和每天的景点。");
        if (trip.getNights() > 0 && tier == null) throw new BizException("请选择酒店档次。");
    }

    /**
     * 无门票项目时费用为零，否则按每人一张票计算。
     */
    private static int ticketCost(TravelPolicy policy, Trip trip) {
        return trip.getTicketName() == null ? 0 : Math.multiplyExact(policy.getTicketUnitCny(), trip.getQty());
    }
}
