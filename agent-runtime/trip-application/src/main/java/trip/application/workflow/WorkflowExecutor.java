package trip.application.workflow;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.application.routing.ExecutionDecision;
import trip.application.tool.ToolExecutorFactory;
import trip.client.api.ToolContract;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TripEvaluationService;

import java.util.*;

/**
 * 执行步骤已确定的请求。进入这里时，路由节点的决定已被应用到工作副本。
 */
@Component
public class WorkflowExecutor {
    /**
     * 固定流程主动查票时，复用规划流程的工具执行和校验机制。
     */
    @Resource
    private ToolExecutorFactory toolExecutorFactory;

    /**
     * 负责展示待确认报价，确认和取消通过单独的预订入口处理。
     */
    @Resource
    private BookingWorkflow booking;

    /**
     * 从工作副本读取行程、试算和订单，统一生成查询答复。
     */
    @Resource
    private QueryWorkflow queries;

    /**
     * 澄清和报价直接答复。其余分支先完成指定操作，再按需查票并汇总用户关心的信息。
     */
    public String execute(ExecutionDecision decision, AgentContext context) throws InterruptedException {
        if (decision.getMode() == ExecutionDecision.Mode.CLARIFY) return decision.getIntent().getQuestion();
        IntentProposal intent = decision.getIntent().getRequest();
        List<String> result = new ArrayList<>();
        switch (decision.getWorkflow()) {
            case CHAT: return "我能按天安排景点、查询酒店和门票、推荐特色饭店。请告诉我城市、天数和人数。";
            case PREVIEW_QUOTE: return previewQuote(context);
            case MODIFY: result.add(recalculatePrice(context, intent)); break;
            case PREFERENCE: result.add("已更新偏好。"); break;
            case QUERY: break;
        }

        if (shouldCheckTickets(intent, context)) checkTickets(context);
        result.addAll(queries.answer(context, intent));
        return result.isEmpty() ? queries.itinerary(context) : String.join("\n", new LinkedHashSet<>(result));
    }

    /**
     * 生成报价并提示用户确认，本次请求不会直接创建订单。
     */
    private String previewQuote(AgentContext context) {
        context.preview();
        return booking.formatQuote(context.getPending());
    }

    /**
     * 沿用已有日程，优先采用本轮指定的住宿档次重新试算。日程尚未编排时仅保留条件。
     */
    private String recalculatePrice(AgentContext context, IntentProposal intent) {
        if (context.getTrip().getSchedule().isEmpty()) return "已记录出行条件，请补充或让我规划每日景点。";
        HotelTier tier = intent.getHotelTier();
        if (tier == null) {
            tier = context.getPlan() == null ? context.getPolicy().defaultTier() : context.getPlan().getHotelTier();
        }
        context.usePlan(context.getTrip(), TripEvaluationService.evaluate(context.getPolicy(), context.getTrip(), tier));
        return queries.price(context);
    }

    /**
     * 仅在用户要求查票、尚无订单且日期、人数、门票齐备时查询库存。
     */
    private boolean shouldCheckTickets(IntentProposal intent, AgentContext context) {
        return intent.getQueries().contains(IntentProposal.Field.TICKET) && context.getOrder() == null
                && context.getTrip().getDate() != null && context.getTrip().getQty() != null
                && context.getTrip().getTicketName() != null;
    }

    /**
     * 程序直接构造查票请求，预占工具额度后执行，拒绝回执作为本次流程的失败处理。
     */
    private void checkTickets(AgentContext context) throws InterruptedException {
        ToolExecutionRequest lookup = ToolExecutionRequest.builder().id("workflow-ticket")
                .name(ToolContract.CHECK_TICKETS).arguments("{}").build();
        List<ToolExecutionRequest> batch = List.of(lookup);
        context.getResources().reserveTools(Collections.singletonList(lookup.name()));
        toolExecutorFactory.create(context).executeBatchWithResults(batch, context.getResources().getRemainingMillis())
                .get(0).requireSuccess();
    }
}
