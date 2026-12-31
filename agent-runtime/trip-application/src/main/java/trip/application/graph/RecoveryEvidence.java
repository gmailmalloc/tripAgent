package trip.application.graph;

import trip.BizException;
import trip.application.agent.AgentContext;
import trip.application.intent.ChangeAuthorization;
import trip.application.intent.AdjustmentScope;
import trip.application.intent.DiningSelection;
import trip.application.tool.ToolCallGuard;
import trip.application.intent.ValidatedIntent;
import trip.application.routing.ExecutionDecision;
import trip.client.api.ToolContract;
import trip.client.dto.AgentSnapshot;
import trip.domain.dining.DiningPreference;
import trip.domain.dining.Restaurant;
import trip.domain.hotel.HotelOffer;
import trip.domain.memory.MemorySnapshot;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripChangePolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;

import java.util.List;

/**
 * 检查点只证明动作已执行。恢复前用当前模拟目录核对影响本轮决策的价格和库存。
 */
final class RecoveryEvidence {
    private RecoveryEvidence() {}

    /**
     * 已路由的固定工作流、规划草稿和完成快照都可能跨版本恢复。仅核实已有证据，不重放模型。
     */
    static void verifyAuthorization(TurnFrame frame, AgentSnapshot input, TravelPolicy policy) {
        AgentSnapshot.State before = input.getState();
        try {
            verifyReplacement(frame, before.getTrip(), policy);
            if (frame.result != null) {
                AgentSnapshot saved = frame.result.getSnapshot();
                verifyRestaurants(before, saved.getState().getRestaurants(), saved.getState().getSummary().getMemory(),
                        frame.text, policy);
                verifyWrites(before, saved.getState().getTrip(), saved.getState().getSummary().getMemory(),
                        saved.getPending() != null, frame.text);
                return;
            }
            if (frame.draft != null) {
                verifyRestaurants(before, frame.draft.getRestaurants(), frame.draft.getSummary().getMemory(),
                        frame.text, policy);
                verifyWrites(before, frame.draft.getTrip(), frame.draft.getSummary().getMemory(),
                        frame.draft.getPending() != null, frame.text);
            }
            if (frame.workflow != null && frame.workflow.getMode() != ExecutionDecision.Mode.CLARIFY) {
                ValidatedIntent intent = frame.workflow.getIntent();
                verifyWrites(before, intent.getCandidate(), intent.getMemory(),
                        frame.workflow.getWorkflow() == ExecutionDecision.Workflow.PREVIEW_QUOTE, frame.text);
            }
        } catch (BizException invalid) {
            throw new BizException(409, "旧草稿的变更授权无法核实，请重新说明本轮需求。");
        }
    }

    /**
     * 已经执行的条件替换必须能还原本轮原票和无票回执。旧版直接修改没有这份证据，
     * 即便已经算完、尚未提交，也只能要求重新发起。
     */
    private static void verifyReplacement(TurnFrame frame, Trip before, TravelPolicy policy) {
        String target = AdjustmentScope.ticketTarget(frame.text);
        if (target == null || target.equals(before.getTicketName())) return;
        if (frame.workflow != null && target.equals(frame.workflow.getIntent().getCandidate().getTicketName()))
            throw stale();
        Trip next = frame.result != null ? frame.result.getSnapshot().getState().getTrip()
                : frame.draft == null ? before : frame.draft.getTrip();
        if (!target.equals(next.getTicketName())) return;
        ExecutionDecision decision = frame.draft == null ? null : frame.draft.getDecision();
        if (decision == null || decision.getMode() != ExecutionDecision.Mode.AGENT) throw stale();
        TripChangePolicy scope = AdjustmentScope.from(decision.getIntent(), null, frame.text, policy);
        Trip original = decision.getIntent().getCandidate();
        ToolCallGuard guard = new ToolCallGuard();
        guard.restore(frame.draft.getCache());
        TicketAvailability receipt = guard.checkedTicket(original);
        if (!target.equals(scope.getAlternativeTicket()) || !scope.canReplaceTicket(original, receipt)
                || !receipt.equals(policy.check(receipt.getQuery()))) throw stale();
    }

    /**
     * 旧版可能把排除条件当作正向口味。新增的推荐必须仍符合本轮约束，
     * 保留原有展示的其他操作不触发重新推荐。
     */
    private static void verifyRestaurants(AgentSnapshot.State before, List<Restaurant> next,
                                          MemorySnapshot memory, String text, TravelPolicy policy) {
        if (next == null || next.isEmpty() || next.equals(before.getRestaurants())) return;
        DiningPreference choice = DiningSelection.resolve(text, policy.getDiningOptions(), memory, null);
        if (choice.getEffect() != DiningPreference.Effect.PREFER && !choice.select(next).equals(next))
            throw stale();
    }

    private static void verifyWrites(AgentSnapshot.State before, Trip next, MemorySnapshot memory,
                                     boolean quoting, String text) {
        ChangeAuthorization.verifyRecoveredWrites(before.getTrip(), next, quoting, text);
        before.getSummary().verifyRecoveredPreferences(memory, before.getMessages().size() + 1, text);
    }

    /**
     * 已生成答复时，报价、历史正文和快照必须一致。不能只修改余票字段后复用旧答复。
     */
    static void verifyCompleted(Trip trip, TravelPolicy policy) {
        if (trip.getPlan() != null) trip.verifyForStorage(policy);
        if (ticketChanged(trip, policy)) throw stale();
    }

    /**
     * 只有尚待模型规划且没有待执行动作时，才允许就地更新当前门票。
     * 旧动作可能依赖原先的无票结论，不能跳过重新决策直接执行。
     */
    static boolean requiresTicketRefresh(AgentContext context, TurnFrame frame) {
        Trip trip = context.getTrip();
        TravelPolicy policy = context.getPolicy();
        if (trip.getPlan() != null) trip.verifyForStorage(policy);
        for (HotelOffer hotel : context.getSearch().getHotels()) {
            if (!hotel.equals(policy.offer(trip, hotel.getHotelTier()))) throw stale();
        }
        for (TripEvaluation trial : context.getSearch().getTrials()) {
            if (!trial.equals(TripEvaluationService.evaluate(policy, trip, trial.getHotelTier()))) throw stale();
        }
        if (context.getGuard().previousTicketChanged(policy, trip.getTicket())) throw stale();
        if (!ticketChanged(trip, policy)) return false;

        ExecutionDecision decision = context.getExecution();
        if (frame.action != null || frame.reply != null || decision == null
                || decision.getMode() != ExecutionDecision.Mode.AGENT
                || !decision.getAllowedTools().contains(ToolContract.CHECK_TICKETS)) throw stale();
        return true;
    }

    private static boolean ticketChanged(Trip trip, TravelPolicy policy) {
        TicketAvailability ticket = trip.getTicket();
        return ticket != null && !ticket.equals(policy.check(ticket.getQuery()));
    }

    private static BizException stale() {
        return new BizException(409, "上次查询依据已变化，未提交旧方案，请重新发送本轮请求。");
    }
}
