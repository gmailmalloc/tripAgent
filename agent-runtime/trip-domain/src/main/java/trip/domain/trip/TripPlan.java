package trip.domain.trip;

import lombok.Value;
import trip.BizException;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.shared.Immutable;
import trip.domain.ticket.TicketAvailability;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 独立的行程版本和持久化版本。推荐列表不参与日程或计价。
 */
@Value
public class TripPlan {
    /**
     * 已收集的出行条件和每日安排，试算及余票都以这份行程为准。
     */
    private Trip trip;

    /**
     * 最近采用的试算，可包含暂时超出预算的方案。
     */
    private TripEvaluation plan;

    /**
     * 最近与行程匹配的余票查询结果，仅表示查票时的供应状态。
     */
    private TicketAvailability ticket;
    private List<Restaurant> restaurants;

    /**
     * 仓储乐观锁版本。即使只更新饭店推荐，也要防止并发写入覆盖对方。
     */
    private long storageVersion;

    public TripPlan(Trip trip, TripEvaluation plan, TicketAvailability ticket,
                    List<Restaurant> restaurants, long storageVersion) {
        this.trip = Objects.requireNonNull(trip);
        this.plan = plan;
        this.ticket = ticket;
        this.restaurants = Immutable.list(restaurants == null ? Collections.emptyList() : restaurants);
        this.storageVersion = storageVersion;
    }

    /**
     * 比较全部业务内容，供仓储决定是否需要写入。
     */
    public boolean sameContent(TripPlan previous) {
        return sameItinerary(previous) && restaurants.equals(previous.restaurants);
    }

    /**
     * 只比较会影响房票预订的内容，单独更新饭店推荐不改变已锁定的方案。
     */
    public boolean sameItinerary(TripPlan previous) {
        return previous != null && trip.equals(previous.trip) && Objects.equals(plan, previous.plan)
                && Objects.equals(ticket, previous.ticket);
    }

    /**
     * 核对行程标识、试算和余票，防止将不同版本的业务结果拼成一个方案。
     */
    public void verifyVersion(TravelPolicy policy) {
        if (trip.getTripId() == null) throw new BizException(409, "缺少行程标识。");
        if (plan != null) verifyEvaluation(policy);
        if (ticket != null && (!ticket.matches(trip) || ticket.isReserved()))
            throw new BizException(409, "余票与行程不匹配，请重新查票。");
    }

    /**
     * 同时检查行程版本和按当前计价规则重新计算的结果，拒绝已失效的试算。
     */
    private void verifyEvaluation(TravelPolicy policy) {
        if (plan.getVersion() != trip.getVersion()
                || !plan.equals(TripEvaluationService.evaluate(policy, trip, plan.getHotelTier())))
            throw new BizException(409, "试算已过期，请重新规划。");
    }
}
