package trip.application.routing;

import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.application.intent.ValidatedIntent;
import trip.client.api.ToolContract;
import trip.domain.booking.BookingOrder;
import trip.domain.trip.Trip;

import java.util.*;

import static trip.application.intent.IntentProposal.Type.*;
import static trip.application.routing.ExecutionDecision.*;

/**
 * 根据已校验的诉求和会话状态选择执行路径，给出本轮工具权限。
 */
@Component
public class ExecutionRouter {
    /**
     * 优先处理澄清和前置条件，再分别路由饭店推荐、行程规划和已有固定步骤的任务。
     */
    public ExecutionDecision route(ValidatedIntent intent, AgentContext state) {
        if (intent.isClarificationRequired()) return new ExecutionDecision(Mode.CLARIFY, null, intent, Set.of());

        IntentProposal request = intent.getRequest();
        boolean planning = needsPlanning(request);
        String question = clarificationFor(intent, state, planning);
        if (question != null) return clarify(intent, question);

        if (request.getType() == RECOMMEND_FOOD) {
            return new ExecutionDecision(Mode.AGENT, null, intent, Set.of(ToolContract.FIND_RESTAURANTS));
        }
        if (planning) return new ExecutionDecision(Mode.AGENT, null, intent, planningTools(intent));
        return routeWorkflow(intent);
    }

    /**
     * 新建和优化行程需要规划。修改行程时，只有授权尝试备选方案才进入规划循环。
     */
    private boolean needsPlanning(IntentProposal request) {
        return request.getType() == CREATE_TRIP || request.getType() == OPTIMIZE_TRIP
                || request.getType() == MODIFY_TRIP && !request.getAlternatives().isEmpty();
    }

    /**
     * 在调用工具前检查订单锁定状态和必需参数，缺少条件时返回给用户的追问。
     */
    private String clarificationFor(ValidatedIntent intent, AgentContext state, boolean planning) {
        IntentProposal.Type type = intent.getRequest().getType();
        Trip trip = intent.getCandidate();
        if (BookingOrder.locked(state.getOrder()) && (planning || type == MODIFY_TRIP || type == PREVIEW_QUOTE))
            return "已有模拟订单，请新建对话规划另一趟行程。";
        if ((type == RECOMMEND_FOOD || planning) && trip.getDestination() == null) return "想去哪个城市？";
        return planning ? missingTripDetails(trip) : null;
    }

    private String missingTripDetails(Trip trip) {
        if (trip.getDays() == null || trip.getQty() == null) return "请补充天数和人数，已给出的条件会保留。";
        if (trip.getTicketName() != null && trip.getStartDate() == null) return "查票需要出发日期，请用 YYYY-MM-DD 补充。";
        return null;
    }

    /**
     * 按候选行程裁剪工具范围，例如不住宿时无需查询酒店，指定门票后才开放查票。
     */
    private Set<String> planningTools(ValidatedIntent intent) {
        Trip trip = intent.getCandidate();
        Set<String> tools = new LinkedHashSet<>(List.of(ToolContract.SEARCH_ATTRACTIONS, ToolContract.EVALUATE_ITINERARY));
        if (trip.getNights() > 0) tools.add(ToolContract.SEARCH_HOTELS);
        if (trip.getTicketName() != null) tools.add(ToolContract.CHECK_TICKETS);
        if (intent.getRequest().getQueries().contains(IntentProposal.Field.RESTAURANTS))
            tools.add(ToolContract.FIND_RESTAURANTS);
        return tools;
    }

    /**
     * 把已知意图映射到固定流程，要求查询门票时单独授予查票权限。
     */
    private ExecutionDecision routeWorkflow(ValidatedIntent intent) {
        Workflow flow = workflowFor(intent.getRequest().getType());
        Mode mode = flow == Workflow.QUERY || flow == Workflow.CHAT ? Mode.QUERY : Mode.WORKFLOW;
        boolean checkTickets = intent.getRequest().getQueries().contains(IntentProposal.Field.TICKET);
        return new ExecutionDecision(mode, flow, intent, checkTickets ? Set.of(ToolContract.CHECK_TICKETS) : Set.of());
    }

    private Workflow workflowFor(IntentProposal.Type type) {
        switch (type) {
            case QUERY: return Workflow.QUERY;
            case CHAT: return Workflow.CHAT;
            case PREVIEW_QUOTE: return Workflow.PREVIEW_QUOTE;
            case UPDATE_PREFERENCE: return Workflow.PREFERENCE;
            case MODIFY_TRIP: return Workflow.MODIFY;
            default: throw new IllegalArgumentException("未处理的意图");
        }
    }

    /**
     * 保留已识别的候选条件用于后续补充，澄清分支不开放工具。
     */
    private ExecutionDecision clarify(ValidatedIntent intent, String reason) {
        return new ExecutionDecision(Mode.CLARIFY, null,
                new ValidatedIntent(intent.getRequest(), intent.getCandidate(), intent.getMemory(), reason), Set.of());
    }
}
