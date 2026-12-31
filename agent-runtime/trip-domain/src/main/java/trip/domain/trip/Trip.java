package trip.domain.trip;

import lombok.Value;
import trip.BizException;
import trip.domain.dining.Restaurant;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.planning.contract.BookableTripSnapshot;
import trip.domain.shared.Immutable;
import trip.domain.ticket.TicketAvailability;

import java.beans.ConstructorProperties;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 行程聚合根。日期按天，房票按全员总额计价。
 */
@Value
public class Trip {
    public static final String PRODUCT_SEPARATOR = " · ";
    public static final String ALL_DAY = "全天";
    public static final int MAX_DAYS = 31;
    public static final int MAX_TRAVELERS = 1000;

    /**
     * 首次实际修改时分配的行程标识，后续多轮调整沿用同一标识。
     */
    private String tripId;

    /**
     * 旅行条件或日程发生变化时递增。试算与报价用它判断是否仍适用于当前行程。
     */
    private int version;

    /**
     * 允许多轮补齐的出行条件，合并后统一判断是否必须重新编排。
     */
    private TripRequirement requirement;

    /**
     * 按天连续排列的景点安排。收集条件期间允许为空，提交日程时要求覆盖全部天数。
     */
    private List<DayPlan> schedule;

    /**
     * 与本版行程相符的最近一次试算。更换住宿档次只改变试算，不推进行程业务版本。
     */
    private TripEvaluation plan;

    /**
     * 仅保留产品、日期、场次和人数均匹配的查询回执。
     */
    private TicketAvailability ticket;

    /**
     * 与当前城市和偏好匹配的推荐，不参与计价和锁单。
     */
    private List<Restaurant> restaurants;

    /**
     * 重建历史行程的基础条件与日程，关联结果由 restore 统一核验。
     */
    @ConstructorProperties({"tripId","version","destination","startDate","days","qty","budget","ticketName","ticketDay","schedule"})
    private Trip(String tripId, int version, String destination, LocalDate startDate, Integer days,
                 Integer qty, Integer budget, String ticketName, Integer ticketDay, List<DayPlan> schedule) {
        this(tripId, version, new TripRequirement(destination, startDate, days, qty, budget, ticketName, ticketDay),
                schedule == null ? Collections.emptyList() : Immutable.list(schedule), null, null, Collections.emptyList());
        if (!this.schedule.isEmpty()) validateSchedule(this.schedule);
    }

    private Trip(String tripId, int version, TripRequirement requirement, List<DayPlan> schedule,
                 TripEvaluation plan, TicketAvailability ticket, List<Restaurant> restaurants) {
        this.tripId = tripId;
        this.version = version;
        this.requirement = requirement;
        this.schedule = schedule;
        this.plan = plan;
        this.ticket = ticket;
        this.restaurants = restaurants;
    }

    public static Trip empty() {
        return new Trip(null, 0, null, null, null, null, null, null, null, null);
    }

    /**
     * 从持久化快照恢复聚合。旧版本把试算、余票和推荐分开保存，装配时校验它们的归属。
     */
    public static Trip restore(Trip itinerary, TripEvaluation plan, TicketAvailability ticket,
                               List<Restaurant> restaurants) {
        if (plan != null && plan.getVersion() != itinerary.version)
            throw new BizException(409, "试算已过期，请重新规划。");
        if (ticket != null && (!ticket.matches(itinerary) || ticket.isReserved()))
            throw new BizException(409, "余票与行程不匹配，请重新查票。");
        return itinerary.withResults(plan, ticket,
                restaurants == null ? Collections.emptyList() : Immutable.list(restaurants));
    }

    private Trip withResults(TripEvaluation evaluation, TicketAvailability availability, List<Restaurant> places) {
        return new Trip(tripId, version, requirement, schedule, evaluation, availability, places);
    }

    /**
     * 只投影行程本身，查询证据和价格由快照的同级字段承载。
     */
    public Trip itinerary() {
        if (plan == null && ticket == null && restaurants.isEmpty()) return this;
        return withResults(null, null, Collections.emptyList());
    }

    /**
     * 先合并条件，只有实际变化才推进行程版本。原试算随版本失效。
     */
    public Trip update(TripChanges edit) {
        if (edit == null) return this;
        TripRequirement next = requirement.merge(edit);
        if (requirement.equals(next)) return this;
        List<DayPlan> days = requirement.requiresReplan(next)
                ? Collections.emptyList() : replaceTicket(next.getTicketName());
        return revised(next, days);
    }

    /**
     * 同日换票保留其他景点和顺序，避免一次换票隐式清空日程及已有住宿选择。
     */
    private List<DayPlan> replaceTicket(String next) {
        if (schedule.isEmpty() || Objects.equals(getTicketName(), next)) return schedule;
        List<DayPlan> updated = new ArrayList<>(schedule);
        int index = getTicketDay() - 1;
        List<String> stops = new ArrayList<>(schedule.get(index).getAttractions());
        Collections.replaceAll(stops, getTicketName(), next);
        updated.set(index, new DayPlan(getTicketDay(), stops));
        return Immutable.list(updated);
    }

    /**
     * 生成下一版行程，保持已有标识并推进业务版本，让基于旧条件的试算可以被识别。
     */
    private Trip revised(TripRequirement next, List<DayPlan> days) {
        String id = tripId == null ? UUID.randomUUID().toString().replace("-", "") : tripId;
        Trip revised = new Trip(id, Math.incrementExact(version), next, days, null, null, matchingRestaurants(next));
        if (!days.isEmpty()) revised.validateSchedule(days);
        return revised.retainMatchingTicket(ticket);
    }

    /**
     * 校验整份候选日程，只有安排发生变化时才生成新版本。
     */
    public Trip withSchedule(List<DayPlan> candidate) {
        if (candidate == null || candidate.isEmpty() || candidate.stream().anyMatch(Objects::isNull))
            throw new BizException("请一次提交完整的每日景点。");
        return schedule.equals(candidate) ? this : revised(requirement, Immutable.list(candidate));
    }

    /**
     * 核对提交天数，再逐日检查日期顺序和门票项目的位置。
     */
    private void validateSchedule(List<DayPlan> candidate) {
        if (getDays() == null || candidate.size() != getDays())
            throw new BizException("请一次提交完整的每日景点。");
        for (int i = 0; i < getDays(); i++) validateDay(candidate.get(i), i + 1);
    }

    /**
     * 要求日序号从 1 开始连续递增，指定的门票项目只能出现在约定的那一天。
     */
    private void validateDay(DayPlan day, int expectedDay) {
        if (day == null || day.getDay() != expectedDay) throw new BizException("行程必须从第 1 天连续排列。");
        if (getTicketName() != null && day.getAttractions().contains(getTicketName()) != getTicketDay().equals(expectedDay))
            throw new BizException("请仅在第 " + getTicketDay() + " 天安排" + getTicketName() + "。");
    }

    /**
     * 路由校验通过后采纳候选条件。检查点中的候选只包含行程本身，因此从当前聚合重新匹配旧证据。
     */
    public Trip adopt(Trip candidate, TravelPolicy policy) {
        if (sameRevision(candidate)) return this;
        if ((tripId != null && !tripId.equals(candidate.tripId)) || candidate.version != version + 1)
            throw new BizException(409, "行程编号或版本已变化。");
        Trip next = mergeCandidate(candidate);
        if (next.schedule.isEmpty()) return next;
        return next.evaluate(policy, plan == null ? null : plan.getHotelTier());
    }

    /**
     * 规划工具只能对当前行程及其后续版本试算。余票和推荐从聚合重新匹配，不能由候选参数夹带。
     */
    public Trip evaluateCandidate(Trip candidate, TravelPolicy policy, HotelTier tier) {
        if (sameRevision(candidate)) return evaluate(policy, tier);
        if (!Objects.equals(tripId, candidate.tripId) || candidate.version <= version)
            throw new BizException(409, "行程编号或版本已变化。");
        return mergeCandidate(candidate).evaluate(policy, tier);
    }

    private Trip mergeCandidate(Trip candidate) {
        return candidate.withResults(null, null, matchingRestaurants(candidate.requirement)).retainMatchingTicket(ticket);
    }

    /**
     * 试算结果可超出预算，供模型调整方案。只有申请报价时才要求预算可行。
     */
    public Trip evaluate(TravelPolicy policy, HotelTier tier) {
        return withResults(TripEvaluationService.evaluate(policy, this, tier), ticket, restaurants);
    }

    /**
     * 采纳已查证的门票回执。已预订凭证不可作为新的可售库存。
     */
    public Trip recordAvailability(TicketAvailability result) {
        if (!result.matches(this) || result.isReserved()) throw new BizException("余票与当前行程不匹配。");
        return withResults(plan, result, restaurants);
    }

    private Trip retainMatchingTicket(TicketAvailability previous) {
        return previous != null && previous.matches(this) ? withResults(plan, previous, restaurants) : this;
    }

    private List<Restaurant> matchingRestaurants(TripRequirement next) {
        return Objects.equals(getDestination(), next.getDestination()) ? restaurants : Collections.emptyList();
    }

    public Trip clearAvailability() {
        return ticket == null ? this : withResults(plan, null, restaurants);
    }

    /**
     * 饭店只参与展示，不改变日程、试算或可预订状态。
     */
    public Trip recommend(List<Restaurant> candidates) {
        return withResults(plan, ticket, Immutable.list(candidates));
    }

    /**
     * 判断条件或日程是否改变，忽略独立刷新的查询结果和试算。
     */
    public boolean sameRevision(Trip previous) {
        return previous != null && version == previous.version && Objects.equals(tripId, previous.tripId)
                && requirement.equals(previous.requirement) && schedule.equals(previous.schedule);
    }

    /**
     * 锁定预订时还要保护酒店价格和门票证据，饭店推荐不在锁定范围内。
     */
    public boolean sameItinerary(Trip previous) {
        return sameRevision(previous) && Objects.equals(plan, previous.plan) && Objects.equals(ticket, previous.ticket);
    }

    /**
     * 保存前按当前规则复算，防止旧试算或外部构造的错误价格覆盖有效结果。
     */
    public void verifyForStorage(TravelPolicy policy) {
        if (tripId == null) throw new BizException(409, "缺少行程标识。");
        if (plan != null && !matchesPrice(policy)) throw new BizException(409, "试算已过期，请重新规划。");
    }

    private boolean matchesPrice(TravelPolicy policy) {
        return version == plan.getVersion() && plan.equals(TripEvaluationService.evaluate(policy, this, plan.getHotelTier()));
    }

    /**
     * 预订只接收核验过的事实。报价与确认都重新取快照，同一行程版本改档后金额也必须重新核对。
     */
    public BookableTripSnapshot bookableSnapshot(TravelPolicy policy) {
        if (plan == null || getStartDate() == null || tripId == null || !plan.isFeasible()
                || plan.getTotalCny() <= 0 || !matchesPrice(policy))
            throw new BizException("请先生成日期明确、预算内且有可预订项目的方案。");
        if (getTicketName() != null && (ticket == null || !ticket.isAvailable()
                || !ticket.equals(policy.check(ticket.getQuery()))))
            throw new BizException("请先核实本次行程的余票。");
        return new BookableTripSnapshot(tripId, version, getDestination(), getStartDate(), getNights(),
                getQty(), plan.getHotel(), getProduct(), getDate(), plan.getHotelCny(), plan.getTicketCny(), plan.getTotalCny());
    }

    public String getDestination() { return requirement.getDestination(); }
    public LocalDate getStartDate() { return requirement.getStartDate(); }
    public Integer getDays() { return requirement.getDays(); }
    public Integer getQty() { return requirement.getQty(); }
    public Integer getBudget() { return requirement.getBudget(); }
    public String getTicketName() { return requirement.getTicketName(); }
    public Integer getTicketDay() { return requirement.getTicketDay(); }
    public String getProduct() {
        return getTicketName() == null ? null : getDestination() + PRODUCT_SEPARATOR + getTicketName();
    }

    /**
     * 将相对日序号换算为票务查询使用的实际日期。
     */
    public LocalDate getDate() {
        return getTicketDay() == null || getStartDate() == null ? null : getStartDate().plusDays(getTicketDay() - 1);
    }

    public String getSession() { return ALL_DAY; }
    public int getNights() { return getDays() == null ? 0 : getDays() - 1; }
}
