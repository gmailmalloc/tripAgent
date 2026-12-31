package trip.application.tool;

import trip.application.agent.RunTimer;
import dev.langchain4j.agent.tool.Tool;
import lombok.Value;
import trip.BizException;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.client.api.ToolContract;
import trip.domain.dining.Restaurant;
import trip.domain.dining.DiningPreference;
import trip.domain.gateway.TravelGateway;
import trip.domain.hotel.HotelOffer;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.*;

import java.util.List;

import static trip.application.intent.IntentProposal.Adjust.SCHEDULE;

/**
 * 读操作可并发。只有试算工具能替换当前候选，交易不属于模型工具。
 */
public final class TripTools {
    /**
     * 从工作副本读取已校验的行程条件和授权，查询任务持有各自的只读副本。
     */
    private final AgentContext context;

    /**
     * 通过业务网关获取模拟供给，费用和约束由领域规则计算。
     */
    private final TravelGateway suppliers;

    public TripTools(AgentContext context, TravelGateway suppliers) {
        this.context = context;
        this.suppliers = suppliers;
    }

    private String city() {
        String city = context.getTrip().getDestination();
        if (city == null) throw new BizException("请先提供目的地。");
        return city;
    }

    /**
     * 以当前行程的门票、日期和人数发起查询，模型不能在查票参数里临时更换条件。
     */
    @Tool(name=ToolContract.CHECK_TICKETS, description="通过 MCP 查询当前指定门票的模拟余票，不锁票。")
    @Step(value="查询模拟余票", batch=true)
    public TicketAvailability checkTickets() {
        city();
        Trip trip = context.getTrip();
        if (trip.getTicketName() == null || trip.getDate() == null || trip.getQty() == null)
            throw new BizException("查票需要门票名称、日期和人数。");
        TicketAvailability ticket;
        try (RunTimer timer = new RunTimer(context.getResources().getTurnId(), "ticketLookup")) {
            ticket = suppliers.tickets(TicketQuery.from(trip));
        }
        validateTicket(trip, ticket);
        return ticket;
    }

    /**
     * 核对票务条件、预订状态及单价，防止使用与当前试算不一致的回执。
     */
    private void validateTicket(Trip trip, TicketAvailability ticket) {
        if (!ticket.matches(trip) || ticket.isReserved() || ticket.getUnitCny() != context.getPolicy().getTicketUnitCny())
            throw new BizException("票务结果与请求不符。");
    }

    @Value
    public static class HotelOptions { private List<HotelOffer> hotels; }

    /**
     * 按当前行程查询住宿候选，后续试算只接受已经查到的档次。
     */
    @Tool(name=ToolContract.SEARCH_HOTELS, description="查询目的地模拟住宿套餐，价格为全员整段住宿。")
    @Step(value="查询酒店", batch=true)
    public HotelOptions searchHotels() {
        city();
        return new HotelOptions(List.copyOf(suppliers.hotels(context.getTrip())));
    }

    @Value
    public static class AttractionOptions { private List<Attraction> attractions; }

    /**
     * 查询目的地的景点候选，后续据此核对每日安排和可替换的门票项目。
     */
    @Tool(name=ToolContract.SEARCH_ATTRACTIONS, description="查询当地模拟景点、主题和是否需要门票。")
    @Step(value="搜索景点", batch=true)
    public AttractionOptions searchAttractions() {
        return new AttractionOptions(List.copyOf(suppliers.attractions(city())));
    }

    @Value
    public static class RestaurantOptions { private List<Restaurant> candidates; }

    /**
     * 使用当前城市与本轮有效的口味偏好查询饭店，只更新推荐列表。
     */
    @Tool(name=ToolContract.FIND_RESTAURANTS, description="按会话偏好推荐当地特色饭店和招牌菜。独立推荐，不排入日程、不计费。")
    @Step(value="推荐特色饭店", batch=true)
    public RestaurantOptions restaurants() {
        DiningPreference choice = context.diningPreference();
        return new RestaurantOptions(choice.select(suppliers.restaurants(city(), choice.searchFlavor())));
    }

    /**
     * 模型可提出日程、住宿档次和替代门票，金额和可行性由程序计算。
     */
    @Value
    public static class EvaluateItineraryRequest implements ToolContract.Evaluation {
        /**
         * 省略日程时沿用候选行程中的安排，便于仅调整住宿。
         */
        private List<DayPlan> schedule;
        private HotelTier hotelTier;

        /**
         * 拟替换的收费景点名称，必须满足无票、获授权且已查到候选三个条件。
         */
        private String alternative;
    }

    /**
     * 先检查行程能否编辑，再校验替换门票、编排日程和选择住宿的依据。
     * 通过后调用领域服务试算并更新当前方案。即使超预算也返回实际差额，供模型决定下一步。
     */
    @Tool(name=ToolContract.EVALUATE_ITINERARY, description="过夜须先查酒店，编排日程或换票须先查景点。单独试算房票费用；超预算后才可按授权改档。")
    @Step("试算房票预算")
    public TripEvaluation evaluateItinerary(EvaluateItineraryRequest request) {
        context.requireEditable();
        Trip original = context.getTrip();
        IntentProposal intent = context.getExecution().getIntent().getRequest();
        Trip candidate = replaceTicket(original, request.getAlternative());
        candidate = applySchedule(candidate, request.getSchedule(), intent);
        validateSchedule(original, candidate);

        HotelTier tier = request.getHotelTier();
        if (candidate.getNights() > 0) validateHotel(tier);
        return context.evaluate(candidate, tier);
    }

    /**
     * 同时满足已查无票和用户授权时，允许从已查到的收费景点中选择替代项。
     */
    private Trip replaceTicket(Trip original, String alternative) {
        if (alternative == null) return original;
        Trip revised = context.getAdjustments().replaceTicket(original, alternative,
                context.getGuard().checkedTicket(original));
        if (!context.getSearch().hasAttraction(alternative, true))
            throw new BizException("替代项必须来自已查到的收费景点。");
        return revised;
    }

    /**
     * 首次编排可直接提交日程，修改已有安排须单独获得重排授权。
     */
    private Trip applySchedule(Trip candidate, List<DayPlan> schedule, IntentProposal intent) {
        if (schedule == null) return candidate;
        if (!candidate.getSchedule().isEmpty() && !candidate.getSchedule().equals(schedule)
                && !intent.getAlternatives().contains(SCHEDULE))
            throw new BizException("日程未授权修改。只换酒店或同日替换门票请省略 schedule。");
        return candidate.withSchedule(schedule);
    }

    /**
     * 试算要求已有每日安排，日程变化时还要核对景点是否来自查询结果。
     */
    private void validateSchedule(Trip original, Trip candidate) {
        if (candidate.getSchedule().isEmpty()) throw new BizException("请先提交每日景点。");
        if (!candidate.getSchedule().equals(original.getSchedule())) context.getSearch().verifyAttractions(candidate);
    }

    /**
     * 先检查酒店是否在候选中，再以用户指定或当前档次为基准检查改档授权。
     */
    private void validateHotel(HotelTier tier) {
        if (!context.getSearch().hasHotel(tier)) throw new BizException("请先查酒店并选择查询到的档次。");
        String rejection = context.getAdjustments().hotelRejection(context.getTrip(), tier);
        if (rejection != null) throw new BizException(rejection);
    }
}
