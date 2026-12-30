package trip.application.agent;

import lombok.Getter;
import lombok.Value;
import trip.BizException;
import trip.application.intent.ValidatedIntent;
import trip.application.memory.MemoryCoverage;
import trip.application.routing.ExecutionDecision;
import trip.application.tool.ToolCallGuard;
import trip.client.api.ToolContract;
import trip.client.dto.*;
import trip.domain.booking.*;
import trip.domain.dining.Restaurant;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 本轮工作副本。只有 finish 追加完整问答，由应用层在本轮执行成功后提交。
 */
public final class AgentContext {
    /**
     * 本轮唯一的额度账本，意图、记忆、规划和工具调用共同使用。
     */
    @Getter
    private final ExecutionBudget resources;

    /**
     * 按批次记录工具是否带来新信息，供下一次规划判断是否停止。
     */
    @Getter
    private final ProgressTracker tracker = new ProgressTracker();

    /**
     * 本轮查询到的候选、试算记录和待反馈给模型的缺失项。
     */
    @Getter
    private final PlanSearch search = new PlanSearch();

    /**
     * 缓存本轮已成功查询的只读结果，相同业务条件下可以复用。
     */
    @Getter
    private final ToolCallGuard guard = new ToolCallGuard();

    /**
     * 意图通过校验后确定的工作流和工具权限，一条用户消息只路由一次。
     */
    @Getter
    private ExecutionDecision execution;

    /**
     * 本轮正在编辑的行程，试算结果和余票都必须与它匹配。
     */
    @Getter
    private Trip trip;

    /**
     * 当前采用的试算结果。可行性和费用由领域规则计算。
     */
    @Getter
    private TripEvaluation plan;

    /**
     * 与当前行程匹配的余票查询结果。行程条件变化导致不匹配时清空。
     */
    @Getter
    private TicketAvailability ticket;

    /**
     * 保留给用户查看的饭店推荐，目的地或偏好变化时清空。
     */
    @Getter
    private List<Restaurant> restaurants;

    /**
     * 已处理的模拟预订结果，订单锁定期间不可继续编辑行程。
     */
    @Getter
    private BookingOrder order;

    /**
     * 等待用户明确确认或取消的报价，存在期间禁止修改行程。
     */
    @Getter
    private BookingQuote pending;

    /**
     * 跨轮保留的偏好事实和已处理的历史消息范围。
     */
    @Getter
    private ConversationSummary summary;

    /**
     * 从会话快照复制的历史，当前问答在 {@link #finish} 中一并追加。
     */
    private final List<AgentSnapshot.HistoryMessage> history;

    /**
     * 供本轮结果展示的执行步骤，与发给模型的工具消息分别维护。
     */
    private final List<ExecutionStep> steps = new ArrayList<>();

    /**
     * 向当前请求推送进度事件，只读工具副本使用空接收器。
     */
    private final Consumer<AgentEvent> emit;

    /**
     * 行程试算、餐饮偏好筛选和预订共用的业务规则。
     */
    @Getter
    private final TravelPolicy policy;

    /**
     * 从会话快照建立工作副本。续跑时再由 {@link #restore} 加载检查点中的变更。
     */
    public AgentContext(TravelPolicy policy, AgentSnapshot snapshot, Consumer<AgentEvent> emit, ExecutionBudget resources) {
        this.policy = Objects.requireNonNull(policy);
        this.emit = emit;
        this.resources = resources;
        AgentSnapshot.State state = snapshot.getState();
        trip = state.getTrip();
        plan = state.getPlan();
        ticket = state.getTicket();
        restaurants = state.getRestaurants();
        order = state.getOrder();
        pending = snapshot.getPending();
        summary = state.getSummary();
        history = new ArrayList<>(state.getMessages());
    }

    /**
     * 接收路由结果，按澄清状态决定是否采纳候选行程及偏好变更。
     */
    public void accept(ExecutionDecision decision) {
        if (execution != null) throw new IllegalStateException("一轮只能路由一次");
        execution = decision;
        ValidatedIntent intent = decision.getIntent();
        if (decision.getAllowedTools().contains(ToolContract.FIND_RESTAURANTS)) restaurants = List.of();
        if (mustKeepCurrentTrip(intent)) return;

        applyCandidate(intent.getCandidate());
        if (!intent.getMemory().equals(summary.getMemory())) {
            summary = summary.advance(summary.getCoveredMessages(), intent.getMemory());
            restaurants = List.of();
        }
    }

    /**
     * 需要追问时保护既有日程和订单。首次收集需求时，可先保留已识别的部分信息。
     */
    private boolean mustKeepCurrentTrip(ValidatedIntent intent) {
        return intent.isClarificationRequired()
                && (intent.getRequest() == null || !trip.getSchedule().isEmpty() || order != null);
    }

    /**
     * 行程发生变化时沿用已有住宿档次重新试算。尚无日程时清空原试算。
     */
    private void applyCandidate(Trip candidate) {
        if (candidate.equals(trip)) return;
        if (!Objects.equals(trip.getDestination(), candidate.getDestination())) restaurants = List.of();
        HotelTier tier = plan == null ? null : plan.getHotelTier();
        usePlan(candidate, candidate.getSchedule().isEmpty() ? null : TripEvaluationService.evaluate(policy, candidate, tier));
    }

    public List<AgentSnapshot.HistoryMessage> getHistory() { return Collections.unmodifiableList(history); }
    void summary(ConversationSummary value) { summary = value; }

    public String preferences() {
        return summary.getMemory().getFacts().stream().filter(f -> f.isActive())
                .map(f -> f.getSubject() + "的" + f.getKey() + "：" + f.getValue()).collect(Collectors.joining("，"));
    }

    /**
     * 优先使用本次明确提出的口味，否则从有效偏好中选取来源最新且业务支持的一项。
     */
    public String diningPreference() {
        if (execution != null && execution.getIntent().getRequest().getDiningPreference() != null)
            return execution.getIntent().getRequest().getDiningPreference();
        return summary.getMemory().getFacts().stream().filter(f -> f.isActive())
                .filter(f -> policy.getDiningOptions().contains(f.getValue()))
                .max(Comparator.comparingInt(f -> f.getSource())).map(f -> f.getValue()).orElse(null);
    }

    /**
     * 只读批次复用同一份已验证意图，不重新从用户文本推断偏好。
     */
    public AgentContext readOnlyCopy(AgentSnapshot snapshot) {
        AgentContext copy = new AgentContext(policy, snapshot, ignored -> {}, resources.forRead());
        copy.execution = execution;
        return copy;
    }

    public void progress(String label) { emit.accept(AgentEvent.progress(label)); }
    public void record(ExecutionStep step) { steps.add(step); }

    /**
     * 写入行程前检查待确认报价和已锁定的订单，防止预订依据发生变化。
     */
    public void requireEditable() {
        if (pending != null || BookingOrder.locked(order)) throw new BizException("当前预订锁定了行程。");
    }

    /**
     * 一起替换行程和试算结果，失效的余票及旧订单不再沿用。
     */
    public void usePlan(Trip next, TripEvaluation evaluation) {
        requireEditable();
        if (ticket != null && !ticket.matches(next)) ticket = null;
        trip = next;
        plan = evaluation;
        order = null;
    }

    /**
     * 仅接受与当前行程匹配的余票查询结果，已预订的凭证不能用于再次报价。
     */
    public void rememberTicket(TicketAvailability result) {
        if (!result.matches(trip) || result.isReserved()) throw new BizException("余票与当前行程不匹配。");
        ticket = result;
    }

    public void recommend(List<Restaurant> candidates) { restaurants = List.copyOf(candidates); }

    /**
     * 按当前方案和余票生成待确认报价，等待用户作出预订决定。
     */
    public void preview() {
        pending = Booking.open(policy, trip, plan, ticket, order, pending).getPending();
        order = null;
    }

    /**
     * 把明确的确认或取消指令交给预订聚合，再同步订单与报价状态。
     */
    public void decide(BookingDecision decision) {
        Booking booking = Booking.restore(pending, order).decide(policy, trip, plan, ticket, decision);
        order = booking.getOrder();
        pending = booking.getPending();
    }

    /**
     * 将完整问答、本轮业务状态和执行步骤封装为结果，交由会话服务提交。
     */
    public AgentResult finish(String text, String reply) {
        boolean skip = skipMemoryExtraction(text);
        history.add(new AgentSnapshot.HistoryMessage("human", text, skip));
        history.add(new AgentSnapshot.HistoryMessage("ai", reply));
        AgentSnapshot.State state = new AgentSnapshot.State(trip, plan, ticket, order, history, summary, restaurants);
        return new AgentResult(new AgentSnapshot(state, pending), reply, steps);
    }

    /**
     * 标记后续摘要可跳过的消息。偏好原文只有被完整提取后才能跳过。
     */
    private boolean skipMemoryExtraction(String text) {
        if (execution == null) return true;
        ExecutionDecision.Workflow workflow = execution.getWorkflow();
        if (workflow == ExecutionDecision.Workflow.QUERY || workflow == ExecutionDecision.Workflow.PREVIEW_QUOTE)
            return true;
        if (workflow != ExecutionDecision.Workflow.PREFERENCE) return false;

        /*
         * 事实更新或删除后，历史摘要仍应跳过已完整处理的原文。
         */
        MemoryCoverage coverage = MemoryCoverage.inspect(history.size() + 1, text, summary.getMemory().getFacts());
        return coverage.getStatus() == MemoryCoverage.Status.FULLY_EXTRACTED;
    }

    /**
     * 图节点之间保存的工作副本。已提交历史可从会话重建，执行额度由独立快照保存。
     */
    @Value
    public static class Image {
        private Trip trip;
        private TripEvaluation plan;
        private TicketAvailability ticket;
        private List<Restaurant> restaurants;
        private BookingOrder order;
        private BookingQuote pending;
        private ConversationSummary summary;
        private List<ExecutionStep> steps;
        private ExecutionDecision decision;
        private ProgressTracker.Image progress;
        private ToolCallGuard.Image cache;
        private PlanSearch.Image search;
    }

    public Image getImage() {
        return new Image(trip, plan, ticket, restaurants, order, pending, summary, List.copyOf(steps),
                execution, tracker.getImage(), guard.getImage(), search.getImage());
    }

    /**
     * 在新建的工作副本上恢复中断时的决策、候选、缓存和停滞次数。
     */
    public void restore(Image saved) {
        trip = saved.getTrip();
        plan = saved.getPlan();
        ticket = saved.getTicket();
        restaurants = List.copyOf(saved.getRestaurants());
        order = saved.getOrder();
        pending = saved.getPending();
        summary = saved.getSummary();
        steps.addAll(saved.getSteps());
        execution = saved.getDecision();
        tracker.restore(saved.getProgress());
        guard.restore(saved.getCache());
        search.restore(saved.getSearch());
    }
}
