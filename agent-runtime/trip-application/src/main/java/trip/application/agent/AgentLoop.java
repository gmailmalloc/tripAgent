package trip.application.agent;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import jakarta.annotation.Resource;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Value;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.config.AgentLoopProperties;
import trip.application.graph.ActionData;
import trip.application.tool.ToolExecutor.Outcome;
import trip.application.tool.ToolExecutor;
import trip.application.tool.ToolExecutorFactory;
import trip.client.dto.AgentEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static trip.application.agent.ExecutionBudget.Stop;

/**
 * 规划模型可以提出动作或申请结束。Java 根据已执行的业务结果决定是否交付。
 */
@Component
public class AgentLoop {
    /**
     * 规划与意图识别、摘要共用模型调用策略，每轮额度由上下文传入。
     */
    @Resource
    private ModelInvoker modelInvoker;

    /**
     * 在每次规划前判断能否继续，并按本轮授权和剩余额度筛选工具。
     */
    @Resource
    private CompletionPolicy completionPolicy;

    /**
     * 检查工具结果能否覆盖用户要求，生成补查提示和最终答复。
     */
    @Resource
    private ResultValidator resultValidator;

    /**
     * 按当前工作副本创建执行器，避免不同会话共用候选和工具缓存。
     */
    @Resource
    private ToolExecutorFactory toolExecutorFactory;

    /**
     * 限制本轮累计发出的工具请求数，包括同一批中的多次调用。
     */
    @Resource
    private AgentLoopProperties properties;

    /**
     * 一次规划节点的出口。执行图根据结果转入工具节点、再次规划或结束本轮。
     */
    @Value
    @AllArgsConstructor(access = AccessLevel.PRIVATE)
    public static class Decision {
        /**
         * 模型提出的整批工具请求，交给工具节点校验和执行。
         */
        private ActionData action;

        /**
         * 可向用户交付的答复，只有结束分支携带。
         */
        private String reply;

        /**
         * 要求模型带着缺失项重新规划，本次没有待执行的工具。
         */
        private boolean repair;

        static Decision callTools(AiMessage response) {
            return new Decision(ActionData.from(response), null, false);
        }

        static Decision repair() {
            return new Decision(null, null, true);
        }

        static Decision finished(String reply) {
            return new Decision(null, reply, false);
        }
    }

    /**
     * 一次调用只决定下一步，后续循环由执行图驱动。
     * 先检查停止条件，再询问模型。有工具请求时将动作交给 {@link #execute}，否则检查是否需要补查或交付。
     */
    public Decision decide(AgentContext context, ContextManager memory, int turn, int callsUsed,
                           Consumer<AgentEvent> emit) throws Exception {
        Optional<Stop> stop = completionPolicy.stopBeforePlanning(context, turn, callsUsed);
        if (stop.isPresent()) {
            return Decision.finished(deliver(context, stop.get(), emit));
        }

        AiMessage response = requestPlan(context, memory, turn);
        if (response.hasToolExecutionRequests()) {
            return Decision.callTools(response);
        }
        if (requestCorrectionIfNeeded(context, turn)) {
            return Decision.repair();
        }
        return Decision.finished(deliver(context, Stop.ANSWER, emit));
    }

    /**
     * 把当前可用工具、试算结果和待补查项组装为请求。模型据此决定下一步动作。
     */
    private AiMessage requestPlan(AgentContext context, ContextManager memory, int turn) throws Exception {
        context.progress(turn == 0 ? "正在规划候选方案…" : "正在根据结果调整下一步…");
        ChatRequest request = memory.request(completionPolicy.tools(context));
        /*
         * 只有模型调用成功才消费反馈，失败后仍可从检查点恢复。
         */
        AiMessage response = modelInvoker.invoke(request, context.getResources(), ModelInvoker.Stage.PLANNING);
        context.getSearch().consumeFeedback();
        return response;
    }

    /**
     * 模型申请结束时，若仍有规划轮次，允许针对未完成的要求再规划一次。补查原因由 {@link ResultValidator#feedback} 给出。
     */
    private boolean requestCorrectionIfNeeded(AgentContext context, int turn) {
        String missing = resultValidator.feedback(context);
        if (!completionPolicy.hasPlanningTurn(turn + 1)) return false;
        if (!context.getSearch().requestCorrection(missing)) return false;

        context.progress("正在补齐尚未核实的旅行要求…");
        return true;
    }

    /**
     * 先选取当前行程版本的可行试算，再验收并推送答复。模型的自由文本不直接对用户展示。
     */
    public String deliver(AgentContext context, Stop reason, Consumer<AgentEvent> emit) {
        context.getSearch().select(context);
        String missing = resultValidator.feedback(context);
        Stop outcome = deliveryReason(context, reason, missing);
        context.getResources().stop(outcome);

        String reply = stopNotice(outcome) + ResultValidator.requireReply(resultValidator.check(context, missing));
        emitReply(reply, emit);
        return reply;
    }

    /**
     * 只有模型声明且程序可证明的目标才允许直接交付。其他情况继续让模型根据回执决策。
     * 提前交付复用正式的候选选择、验收和回复通道。
     */
    public Optional<String> finishIfReady(AgentContext context, Consumer<AgentEvent> emit) {
        ResultValidator.GoalStatus status = resultValidator.goalStatus(context);
        if (status == ResultValidator.GoalStatus.IN_PROGRESS) return Optional.empty();
        Stop stop = status == ResultValidator.GoalStatus.SATISFIED ? Stop.ANSWER : Stop.MISSING;
        return Optional.of(deliver(context, stop, emit));
    }

    /**
     * 保留提前停止的原因。正常结束时再区分要求未满足、方案冲突和成功交付。
     */
    private Stop deliveryReason(AgentContext context, Stop reason, String missing) {
        if (reason != Stop.ANSWER) return reason;
        if (missing != null) return Stop.MISSING;
        if (context.getPlan() != null && !context.getPlan().isFeasible()) return Stop.CONFLICT;
        return Stop.ANSWER;
    }

    private String stopNotice(Stop reason) {
        switch (reason) {
            case LIMIT: return "已达本轮执行额度，停止继续尝试。";
            case STAGNANT: return "继续查询没有取得新进展，已停止搜索。";
            default: return "";
        }
    }

    private void emitReply(String reply, Consumer<AgentEvent> emit) {
        /*
         * 只有已验收文字可进入 SSE，进度在整个执行期间单独推送。
         */
        for (String part : reply.split("(?<=[。！？\\n])")) emit.accept(AgentEvent.delta(part));
    }

    /**
     * 先校验整批 ID 和额度。所有只读任务成功后才合并，串行写操作仍独占一个图节点。
     */
    public void execute(AgentContext context, ContextManager memory,
                        ActionData action, Set<String> ids) throws InterruptedException {
        AiMessage response = action.getMessage();
        List<ToolExecutionRequest> calls = response.toolExecutionRequests();
        Set<String> batchIds = validateBatch(calls, ids);
        boolean reads = calls.stream().allMatch(ToolExecutor::canBatch);
        context.getResources().reserveTools(calls.stream().map(ToolExecutionRequest::name).collect(Collectors.toList()));
        ids.addAll(batchIds);

        ToolExecutor executor = toolExecutorFactory.create(context);
        List<Outcome<?>> observations = reads
                ? executor.executeBatchWithResults(calls, context.getResources().getRemainingMillis())
                : executeExclusive(executor, calls);
        context.getTracker().finishBatch();
        memory.record(response, observations);
    }

    /**
     * 试算会修改工作副本，必须单独调用。混合批次逐项返回拒绝回执，整批均不执行。
     */
    private List<Outcome<?>> executeExclusive(ToolExecutor executor, List<ToolExecutionRequest> calls)
            throws InterruptedException {
        boolean invalidBatch = calls.size() > 1;
        List<Outcome<?>> observations = new ArrayList<>();
        for (ToolExecutionRequest call : calls) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            observations.add(invalidBatch
                    ? Outcome.rejected(call, "本批均未执行。试算必须单独执行，请分轮调用。")
                    : executor.executeWithResult(call));
        }
        return observations;
    }

    /**
     * 在预占额度前检查总数及请求 ID，防止批内或跨批重复导致回执无法配对。
     */
    private Set<String> validateBatch(List<ToolExecutionRequest> calls, Set<String> previousIds) {
        if (previousIds.size() + calls.size() > properties.getMaxCalls()) {
            throw new BizException(400, "本次工具次数过多，请缩小调整范围。", BizException.Kind.TURN_LIMIT);
        }
        Set<String> batchIds = new HashSet<>();
        for (ToolExecutionRequest call : calls) {
            String id = call.id();
            if (id == null || id.isBlank() || previousIds.contains(id) || !batchIds.add(id)) {
                throw new BizException(502, "重复的模型工具请求，已停止本轮。", BizException.Kind.PROTOCOL);
            }
        }
        return batchIds;
    }
}
