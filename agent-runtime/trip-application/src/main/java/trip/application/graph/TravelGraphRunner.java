package trip.application.graph;

import jakarta.annotation.Resource;
import org.bsc.async.AsyncGenerator.Cancellable;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.NodeOutput;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.*;
import trip.application.agent.AgentLoop.Decision;
import trip.application.agent.ExecutionBudget.Image;
import trip.application.config.AgentLoopProperties;
import trip.application.graph.TravelState.Stage;
import trip.application.graph.TravelState.Update;
import trip.application.intent.IntentProposal;
import trip.application.intent.IntentRecognitionService;
import trip.application.intent.ValidatedIntent;
import trip.application.port.ModelOptions;
import trip.application.routing.ExecutionDecision;
import trip.application.routing.ExecutionRouter;
import trip.application.workflow.WorkflowExecutor;
import trip.client.api.ToolContract;
import trip.client.dto.*;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Trip;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 单例仅保存依赖。每次请求创建独立的图和节点工作区，恢复时重新绑定当前 SSE 回调。
 */
@Component
public class TravelGraphRunner {
    private static final Logger LOG = LoggerFactory.getLogger(TravelGraphRunner.class);

    /**
     * 新任务从零计数，恢复任务继承已使用的时间、请求次数和 Token。
     */
    @Resource
    private ExecutionBudgetFactory budgets;

    /**
     * 限制图的总步数和每轮可尝试的意图识别次数。
     */
    @Resource
    private AgentLoopProperties properties;

    /**
     * 本轮共享的模拟供给规则，供试算和报价复核使用。
     */
    @Resource
    private TravelPolicy policy;

    /**
     * 把当前模型名称写入草稿，恢复时据此拒绝跨模型续跑。
     */
    @Resource
    private ModelOptions modelOptions;

    /**
     * 按本轮输入创建上下文，恢复时重建原来的消息窗口和工具回执。
     */
    @Resource
    private ContextManagerFactory contexts;

    /**
     * 负责生成意图提案和校验提案。两个动作分属不同图节点。
     */
    @Resource
    private IntentRecognitionService recognition;

    /**
     * 根据已验证的意图和当前预订状态，决定执行路径与可用工具。
     */
    @Resource
    private ExecutionRouter router;

    /**
     * 处理查询、澄清、指定修改和报价等由程序确定步骤的请求。
     */
    @Resource
    private WorkflowExecutor workflows;

    /**
     * 每次进入 MODEL 只做一次决策。下一步由图的条件边调度。
     */
    @Resource
    private AgentLoop loop;

    /**
     * 从一条用户消息开始执行，返回可提交的本轮结果。
     * 新请求从 PREPARE 开始。恢复时先验证草稿，已有最终结果则直接复用，否则从检查点继续。
     * 阅读节点顺序可从 {@link TravelGraphDefinition} 转到 {@link Nodes#route} 和 {@link Nodes#model}。
     */
    public AgentResult run(GraphRun run, AgentSnapshot input, String text, Consumer<AgentEvent> emit) throws Exception {
        RunnableConfig config = run.getConfig();
        TurnFrame frame = initialFrame(run, text);
        GraphInput graphInput;
        if (run.isResume()) {
            Checkpoint checkpoint = run.getCheckpoint();
            frame = restoreFrame(run, checkpoint, text);
            RecoveryEvidence.verifyAuthorization(frame, input, policy);
            emit.accept(AgentEvent.progress("正在恢复上次中断的行程任务…"));
            if (frame.result != null) return restoredResult(frame);
            graphInput = GraphInput.resume(checkpoint);
        } else {
            graphInput = GraphInput.args(new Update(frame, Stage.PREPARE).asMap());
        }

        /*
         * 失败节点可能已调用模型但尚未写入下一检查点，只合并同一恢复点的最新用量。
         */
        Image priorFailure = run.getSavedUsage();
        if (priorFailure != null) frame.resources = priorFailure;
        Nodes nodes = new Nodes(frame, input, emit);
        return executeGraph(run, nodes, graphInput, config);
    }

    /**
     * 记录本轮输入及会话身份，供后续恢复时逐项核对。
     */
    private TurnFrame initialFrame(GraphRun run, String text) {
        TurnFrame frame = new TurnFrame();
        frame.runId = run.getId();
        frame.sessionId = run.getSessionId();
        frame.version = run.getVersion();
        frame.text = text;
        frame.model = modelOptions.getModel();
        return frame;
    }

    /**
     * 恢复前核对快照结构、任务、会话版本、原文和模型，防止旧决定作用于不同的行程。
     */
    private TurnFrame restoreFrame(GraphRun run, Checkpoint checkpoint, String text) {
        TurnFrame frame = new TravelState(checkpoint.state()).getFrame();
        if (frame.schema != TurnFrame.CURRENT_SCHEMA)
            throw new BizException(409, "运行时已升级，请放弃旧草稿后重新发送本轮，历史行程不受影响。");
        if (!run.getId().equals(frame.runId) || frame.version != run.getVersion()
                || !run.getSessionId().equals(frame.sessionId) || !text.equals(frame.text)
                || !Objects.equals(frame.model, modelOptions.getModel()))
            throw new BizException(409, "检查点与当前会话或模型不匹配。");
        return frame;
    }

    /**
     * 执行图已完成但会话尚未提交时复用原结果，仍需重新检查报价有效期。
     */
    private AgentResult restoredResult(TurnFrame frame) {
        AgentResult result = checkedResult(frame.result);
        Trip trip = result.getSnapshot().getState().restoreTrip();
        RecoveryEvidence.verifyCompleted(trip, policy);
        logSummary(frame.runId, "RESTORED", frame.resources);
        return result;
    }

    /**
     * 将本轮工作区绑定到执行图。无论正常结束、失败或中断，都释放执行流并记录用量。
     */
    private AgentResult executeGraph(GraphRun run, Nodes nodes, GraphInput input, RunnableConfig config) throws Exception {
        CompiledGraph<TravelState> graph = TravelGraphDefinition.build(nodes,
                new CheckpointBoundary(run, Thread.currentThread()), properties.getGraphSteps());
        Cancellable<NodeOutput<TravelState>> execution = graph.stream(input, config);
        boolean completed = false;
        try {
            AgentResult result = awaitResult(execution, nodes.frame);
            completed = true;
            return result;
        } catch (RuntimeException failure) {
            throw unwrapFailure(failure);
        } finally {
            execution.cancel(true);
            recordUsage(run, nodes.context.getResources(), completed);
        }
    }

    /**
     * 消费执行流直至结束，只有到达 END 且 FINISH 已生成结果时才允许返回。
     */
    private AgentResult awaitResult(Cancellable<NodeOutput<TravelState>> execution, TurnFrame frame)
            throws InterruptedException {
        NodeOutput<TravelState> end = execution.stream().reduce((a, b) -> b).orElseThrow();
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!end.isEND() || frame.result == null) throw new BizException(409, "任务中断，请继续本轮。");
        return checkedResult(frame.result);
    }

    /**
     * 从异步框架包装的异常中找回业务错误或线程中断，交给上层决定能否续跑。
     */
    private RuntimeException unwrapFailure(RuntimeException failure) throws InterruptedException {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BizException) return (BizException) cause;
            if (cause instanceof InterruptedException) throw (InterruptedException) cause;
        }
        return failure;
    }

    /**
     * 成功节点的快照已随图保存。失败时另存已消耗的额度，重试不能重置计数。
     */
    private void recordUsage(GraphRun run, ExecutionBudget resources, boolean completed) {
        if (!completed) resources.stop(ExecutionBudget.Stop.FAILURE);
        Image usage = resources.getImage();
        if (!completed) run.saveUsage(usage);
        logSummary(run.getId(), completed ? "READY" : "FAILED", usage);
    }

    /**
     * 每轮只保留一条摘要，不记录对话、工具参数或密钥。
     */
    private void logSummary(String runId, String status, Image usage) {
        if (usage == null) return;
        String id = RunTimer.turnId(runId);
        LOG.info("trip run={} status={} stop={} ms={} requests={} tokens={} tools={}",
                id, status, usage.getStop(), usage.getElapsedMillis(), usage.getRequests(),
                usage.getInputTokens() + usage.getOutputTokens(),
                usage.getToolCalls().values().stream().mapToInt(Integer::intValue).sum());
    }

    /**
     * 新生成和恢复的结果共用同一条过期检查，过期报价不能再次交给用户确认。
     */
    private static AgentResult checkedResult(AgentResult result) {
        if (result.getSnapshot().getPending()!=null && result.getSnapshot().getPending().getExpiresAt()<=System.currentTimeMillis()/1000.0)
            throw new BizException(409,"上次生成的报价已经失效，请重新申请。");
        return result;
    }

    /**
     * 单个图节点的动作。返回值同时携带本轮快照和下一阶段。
     */
    @FunctionalInterface
    interface Node {
        Update execute() throws Exception;
    }

    /**
     * 每次运行独立创建的节点工作区。多个会话可以共用外层执行器，各自维护这里的可变状态。
     */
    final class Nodes {
        /**
         * 各节点共享的本轮草稿，在节点切换时冻结为检查点。
         */
        private final TurnFrame frame;

        /**
         * 本次连接的事件接收方，恢复时由新请求重新传入。
         */
        private final Consumer<AgentEvent> emit;

        /**
         * 候选行程、记忆和工具结果的工作副本，只有完成整轮才生成待提交快照。
         */
        private final AgentContext context;

        /**
         * 负责组装下一次模型请求，保存最近消息和工具调用与回执的对应关系。
         */
        private ContextManager memory;

        /**
         * 只在恢复后进入下一次规划前补查，正常运行和未变化的快照不会重复查票。
         */
        private boolean refreshTicket;

        /**
         * 从已提交的会话快照建立工作副本。已有草稿时，再覆盖本轮尚未提交的变化和上下文窗口。
         */
        Nodes(TurnFrame frame, AgentSnapshot original, Consumer<AgentEvent> emit) throws InterruptedException {
            this.frame=frame;
            this.emit=emit;
            context = new AgentContext(policy, original, emit, budgets.create(frame.resources, frame.runId), frame.text);
            if (frame.draft!=null) {
                context.restore(frame.draft);
                memory = contexts.create(context, frame.text, frame.model, frame.memory);
                refreshTicket = RecoveryEvidence.requiresTicketRefresh(context, frame);
                if (refreshTicket) {
                    context.invalidateTicket();
                    memory.discardTicketMessages();
                }
            }
        }

        /**
         * 所有节点的公共执行入口。FINISH 可在额度耗尽后完成收尾，其余节点先检查剩余时间。
         */
        Update invoke(Stage stage, Node node) throws Exception {
            try {
                if (stage != Stage.FINISH) context.getResources().getRemainingMillis();
                return node.execute();
            } catch (BizException failure) {
                if (refreshTicket || !canDeliverPartialResult(failure)) throw failure;
                /*
                 * 限额耗尽时仅交付已执行的结果，不能把未完成的工具批次伪装成成功。
                 */
                frame.action = null;
                frame.reply = loop.deliver(context, ExecutionBudget.Stop.LIMIT, emit);
                return advance(Stage.FINISH);
            }
        }

        /**
         * 仅在自主规划已产生实际试算结果且触发整轮限额时，允许交付已有方案。
         */
        private boolean canDeliverPartialResult(BizException failure) {
            return failure.getKind() == BizException.Kind.TURN_LIMIT && context.getExecution() != null
                    && context.getExecution().getMode() == ExecutionDecision.Mode.AGENT
                    && !context.getSearch().getTrials().isEmpty();
        }

        /**
         * 每次节点推进时冻结本轮额度和工作状态，恢复时两者从同一位置继续。
         */
        private Update advance(Stage next) throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            frame.resources = context.getResources().getImage();
            frame.draft=context.getImage();
            frame.memory=memory.getImage();
            return new Update(frame, next);
        }

        /**
         * 创建本轮上下文并整理超出窗口的历史，随后进入意图识别。
         */
        Update prepare() throws Exception {
            memory = contexts.create(context, frame.text, frame.model, null);
            context.progress("正在理解旅行需求…");
            return advance(Stage.INTENT);
        }

        /**
         * 一次只请求一份意图提案，先存入草稿，再由 ROUTE 校验。失败尝试同样计数。
         */
        Update intent() throws Exception {
            try {
                frame.intentAttempts++;
                frame.proposal=recognition.recognizeOnce(context,frame.text,memory.getPending(),frame.correction);
                return advance(Stage.ROUTE);
            } catch (BizException error) {
                return intentError(error);
            }
        }

        /**
         * 区分可修正的模型输出和应直接上抛的执行错误。可修正时带上反馈重试，次数耗尽后澄清。
         */
        private Update intentError(BizException error) throws InterruptedException {
            if (error.getKind() == BizException.Kind.TURN_LIMIT) throw error;
            boolean truncated = error.getKind() == BizException.Kind.OUTPUT_LIMIT;
            if (!truncated && (error.getStatus() >= 500 || error.getKind() == BizException.Kind.INPUT_LIMIT)) throw error;
            if (frame.intentAttempts < properties.getIntentAttempts()) {
                frame.correction = truncated ? "上次输出超限。仅返回必要的变更及其完整分句证据，省略未修改字段。"
                        : error.getMessage();
                return advance(Stage.INTENT);
            }
            frame.clarification = clarification(error);
            return advance(Stage.ROUTE);
        }

        /**
         * 用上一版行程与记忆生成澄清结果，避免把未通过校验的修改写回。
         */
        private ValidatedIntent clarification(BizException error) {
            return new ValidatedIntent(null, context.getTrip(), context.getSummary().getMemory(),
                    "本轮未修改。请再明确一下要查询或变更的内容。" + error.getMessage());
        }

        /**
         * 校验提案，再决定路由、记录可见步骤并应用决定。
         * 需要模型重新抽取时先返回 INTENT，不提前执行工具或固定工作流。
         */
        Update route() throws Exception {
            ValidatedIntent intent;
            try {
                intent = resolveIntent();
            } catch (BizException error) {
                if (error.getKind() != BizException.Kind.CLARIFICATION
                        && (frame.intentAttempts < properties.getIntentAttempts() || error.getStatus() >= 500))
                    return intentError(error);
                frame.clarification = clarification(error);
                intent = frame.clarification;
            }

            ExecutionDecision decision = router.route(intent, context);
            recordRoute(intent, decision);
            applyRoute(decision);
            return advance(nextStage(decision.getMode()));
        }

        /**
         * 已有澄清结果时直接沿用。查询历史偏好时先处理待提取的消息，再校验当前提案。
         */
        private ValidatedIntent resolveIntent() throws InterruptedException {
            if (frame.clarification != null) return frame.clarification;
            if (frame.proposal.getQueries().contains(IntentProposal.Field.PREFERENCES)) memory.recall();
            return recognition.validate(frame.proposal, context, frame.text);
        }

        private void recordRoute(ValidatedIntent intent, ExecutionDecision decision) {
            String type = intent.getRequest() == null ? "UNKNOWN" : intent.getRequest().getType().name();
            String path = decision.getMode().name() + (decision.getWorkflow() == null ? "" : "/" + decision.getWorkflow());
            context.record(new ExecutionStep("识别旅行需求", List.of(type), path));
        }

        /**
         * 自主规划立即接收已校验的候选状态。其他路径暂存决定，进入对应节点后再应用。
         */
        private void applyRoute(ExecutionDecision decision) {
            if (decision.getMode() == ExecutionDecision.Mode.AGENT) context.accept(decision);
            else frame.workflow = decision;
            frame.proposal = null;
            frame.clarification = null;
        }

        /**
         * 把业务执行模式转换为图阶段。允许的边由 TravelGraphDefinition 统一声明。
         */
        private Stage nextStage(ExecutionDecision.Mode mode) {
            switch (mode) {
                case AGENT: return Stage.MODEL;
                case QUERY: return Stage.QUERY;
                case WORKFLOW: return Stage.WORKFLOW;
                case CLARIFY: return Stage.CLARIFY;
                default: throw new IllegalStateException("未处理的执行模式 " + mode);
            }
        }

        /**
         * 由 {@link AgentLoop#decide} 决定是否补查、调用工具或结束。对应的下一节点分别是 MODEL、TOOLS、FINISH。
         * 待执行动作先进入快照，因此中断后可以继续执行已决定的工具调用。
         */
        Update model() throws Exception {
            if (refreshTicket) refreshAvailability();
            Decision step=loop.decide(context,memory,frame.decisions,frame.callIds.size(),emit);
            frame.decisions++;
            frame.action=step.getAction();
            frame.reply=step.getReply();
            if (step.isRepair()) return advance(Stage.MODEL);
            return advance(frame.action==null ? Stage.FINISH : Stage.TOOLS);
        }

        /**
         * 补查复用模型工具的授权、执行额度、去重和回执通道。额度不够时不会回退到失效数据。
         */
        private void refreshAvailability() throws InterruptedException {
            context.progress("余票发生变化，正在重新查票…");
            ActionData.Call call = new ActionData.Call("refresh-" + UUID.randomUUID(),
                    ToolContract.CHECK_TICKETS, "{}");
            loop.execute(context, memory, new ActionData(null, Collections.singletonList(call)), frame.callIds);
            if (context.getTicket() == null || !policy.check(context.getTicket().getQuery()).equals(context.getTicket()))
                throw new BizException(409, "余票未能重新核实，请重新查票。");
            refreshTicket = false;
        }

        /**
         * 执行上一节点发出的工具请求，清空待办动作并核验目标，仍有决策空间时返回模型。
         */
        Update tools() throws Exception {
            try (RunTimer timer = new RunTimer(frame.runId, "tools")) {
                loop.execute(context, memory, frame.action, frame.callIds);
            }
            frame.action = null;
            frame.reply = loop.finishIfReady(context, emit).orElse(null);
            return advance(frame.reply == null ? Stage.MODEL : Stage.FINISH);
        }

        /**
         * 在执行节点中接收此前暂存的路由决定，查询与澄清也经此入口生成答复。
         */
        Update workflow() throws Exception {
            context.accept(frame.workflow);
            frame.workflow = null;
            ExecutionDecision decision = context.getExecution();
            String text = workflows.execute(decision, context);
            deliverWorkflowReply(decision, text);
            return advance(Stage.FINISH);
        }

        /**
         * 记录固定流程的结束原因，验证回复非空后将完整答复作为一个文本事件发出。
         */
        private void deliverWorkflowReply(ExecutionDecision decision, String text) {
            boolean clarify = decision.getMode() == ExecutionDecision.Mode.CLARIFY;
            context.getResources().stop(clarify ? ExecutionBudget.Stop.CLARIFY : ExecutionBudget.Stop.WORKFLOW);
            frame.reply = ResultValidator.requireReply(text);
            emit.accept(AgentEvent.delta(frame.reply));
        }

        /**
         * 将工作副本和完整问答冻结为本轮结果。保留结果与额度，只有条件换票保留用于恢复核验的回执。
         */
        Update finish() throws Exception {
            frame.result=context.finish(frame.text,frame.reply);
            frame.resources = context.getResources().getImage();
            if (context.getAdjustments() == null || context.getAdjustments().getAlternativeTicket() == null)
                frame.draft = null;
            frame.memory=null;
            return new Update(frame, Stage.DONE);
        }
    }
}
