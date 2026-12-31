package trip.application.agent;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.*;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.Value;
import trip.BizException;
import trip.application.config.AgentSettings;
import trip.application.intent.IntentProposal;
import trip.application.memory.*;
import trip.application.tool.ToolExecutor.Outcome;
import trip.application.tool.TripTools;
import trip.client.api.ToolContract;
import trip.client.dto.AgentSnapshot.HistoryMessage;
import trip.client.json.Json;
import trip.client.json.JsonShape;
import trip.domain.hotel.HotelOffer;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Attraction;
import trip.domain.trip.Trip;

import java.time.LocalDate;
import java.util.*;

/**
 * 每条用户输入独占一个实例，不与其他会话共享历史或工具结果。
 */
public final class ContextManager {
    private final AgentSettings settings;

    /**
     * 当前工作副本，每次规划都重新读取最新行程、试算和偏好。
     */
    private final AgentContext state;

    /**
     * 当前用户原文。进入多次规划后仍保留同一份输入。
     */
    private final String userText;

    /**
     * 带本轮日期的规划指令，从检查点恢复时沿用原值。
     */
    private final String instructions;
    private final String modelName;

    /**
     * 控制单次请求能容纳多少消息，整轮累计消耗由 {@link ExecutionBudget} 记录。
     */
    private final ContextBudgetManager budget;

    /**
     * 本轮已执行的工具请求及回执，下一次规划据此调整动作。
     */
    private final ToolContext tools;

    /**
     * 处理退出近期窗口的历史原文，保留尚未提取完的偏好。
     */
    private final HistoryConsolidator history;

    /**
     * 近期对话窗口，组装请求时还会按配置截取末尾消息。
     */
    private final List<ChatMessage> recent = new ArrayList<>();

    /**
     * 近期窗口首条消息在会话历史中的下标，也是本次整理旧消息的截止位置。
     */
    private int historyStart;

    ContextManager(AgentContext state, String text, String modelName, ContextBudgetManager budget,
                   HistoryConsolidator history, AgentSettings settings, String instructions, Image saved)
            throws InterruptedException {
        this.state = state;
        this.userText = text;
        this.modelName = modelName;
        this.budget = budget;
        this.settings = settings;
        this.tools = new ToolContext(budget);
        this.history = history;
        if (saved == null) {
            this.instructions = instructions + "\n今天：" + LocalDate.now(settings.getZone());
            selectHistory();
        } else {
            this.instructions = saved.getInstructions();
            restore(saved);
        }
    }

    /**
     * 恢复时先移除包含旧票务证据的工具消息，再交给执行器重新查询。
     */
    public void discardTicketMessages() {
        tools.discardBatchesContaining(ToolContract.CHECK_TICKETS);
    }

    public Map<Integer,String> getPending() { return history.getPending(); }

    /**
     * 用起点和条数定位已提交的近期消息，另外保存本轮工具回执、摘要进度和指令。
     */
    @Value
    public static class Image {
        private int historyStart;
        private int recentCount;
        private HistoryConsolidator.Image history;
        private ToolContext.Image tools;
        private String instructions;
    }

    public Image getImage() {
        return new Image(historyStart,recent.size(),history.getImage(),tools.getImage(),instructions);
    }

    /**
     * 恢复窗口时不得重跑摘要或按新的日期重新组装已完成的请求。
     */
    private void restore(Image data) {
        tools.restore(data.getTools());
        history.restore(data.getHistory());
        historyStart=data.getHistoryStart();
        for (HistoryMessage row: state.getHistory().subList(historyStart,historyStart+data.getRecentCount())) {
            recent.add(("ai".equals(row.getRole()) || "assistant".equals(row.getRole()))
                    ? AiMessage.from(row.getContent()) : UserMessage.from(row.getContent()));
        }
    }

    /**
     * 先排除已覆盖的历史，再按消息条数和 Token 筛选近期对话，将窗口外的旧消息交给摘要处理。
     */
    private void selectHistory() throws InterruptedException {
        List<HistoryMessage> rows = state.getHistory();
        int start = Math.max(state.getSummary().getCoveredMessages(), rows.size() - settings.getHistoryMessages());
        TokenWindowChatMemory window = TokenWindowChatMemory.builder().maxTokens(budget.getHistory(), budget).build();
        List<ChatMessage> candidates = new ArrayList<>();
        for (int i = start; i < rows.size(); i++) candidates.add(historyMessage(rows.get(i)));
        window.set(candidates);
        recent.addAll(window.messages());
        alignHistoryStart(rows.size());
        summarize();
    }

    private ChatMessage historyMessage(HistoryMessage row) {
        switch (row.getRole()) {
            case "human":
            case "user": return UserMessage.from(row.getContent());
            case "ai":
            case "assistant": return AiMessage.from(row.getContent());
            default: throw new BizException("历史消息角色无效，请核对该会话。");
        }
    }

    /**
     * 把窗口起点对齐到用户消息，防止只留下上一轮的回答。
     */
    private void alignHistoryStart(int totalMessages) {
        historyStart = totalMessages - recent.size();
        /*
         * 窗口截断时可能留下失去对应问题的第一条回答。
         */
        if (!recent.isEmpty() && recent.get(0) instanceof AiMessage) {
            recent.remove(0);
            historyStart++;
        }
    }

    /**
     * 查询偏好时主动尝试提取尚未覆盖的历史，仍遵守摘要失败后的重试间隔。
     */
    public void recall() throws InterruptedException {
        if (!history.getPending().isEmpty())
            state.summary(history.advance(state.getSummary(), state.getHistory(), historyStart, true));
    }

    /**
     * 仅整理已离开近期窗口且尚未被摘要覆盖的历史。
     */
    private void summarize() throws InterruptedException {
        if (state.getSummary().getCoveredMessages() < historyStart) {
            state.progress("正在整理历史旅行偏好…");
            state.summary(history.advance(state.getSummary(), state.getHistory(), historyStart, false));
        }
    }

    /**
     * 将本批反馈加入下次请求。若摘要覆盖范围已推进到近期窗口内，同步清理重复上下文。
     */
    void record(AiMessage response, List<Outcome<?>> results) {
        tools.record(response, results);
        if (state.getSummary().getCoveredMessages() > historyStart) {
            recent.clear();
            history.reset();
            historyStart = state.getSummary().getCoveredMessages();
        }
    }

    /**
     * 组装并估算完整请求。过长时先丢弃旧工具批次，再按整轮移除历史并尝试提取偏好。
     */
    ChatRequest request(List<ToolSpecification> availableTools) throws InterruptedException {
        while (true) {
            ChatRequest request = assemble(availableTools);
            if (budget.estimateRequest(request, settings) <= budget.getInputLimit()) return request;
            if (tools.dropOldest()) continue;
            dropOldestTurn();
            summarize();
        }
    }

    /**
     * 移除最早的问题及其回答。历史已空仍放不下请求时，停止本轮并提示缩短输入。
     */
    private void dropOldestTurn() {
        if (recent.isEmpty()) throw new BizException(413, "本轮上下文过长，请缩短输入或减少天数。");
        do {
            recent.remove(0);
            historyStart++;
        } while (!recent.isEmpty() && !(recent.get(0) instanceof UserMessage));
    }

    /**
     * 发给规划模型的结构化输入，包含用户目标、当前业务状态和前几次行动的结果。
     */
    @Value
    private static class PlanningInput implements JsonShape.NonNull {
        private IntentProposal intent;
        private Trip trip;
        private TripEvaluation plan;
        private TicketAvailability ticket;
        private List<MemoryContextProjector.View> preferences;

        /**
         * 已离开近期窗口、仍未完成偏好提取的用户原文。
         */
        private Map<Integer,String> pendingHistory;

        /**
         * 各工具的累计完成次数，帮助模型识别已执行但回执已被裁剪的动作。
         */
        private Map<String,Integer> completed;
        private SearchEvidence search;

        /**
         * 上次验收未满足的要求，为模型下一次选择工具提供依据。
         */
        private String missingRequirements;
        private String user;
    }

    /**
     * 按系统指令、近期对话、本轮规划输入、工具批次的顺序构建消息，并附上可用工具。
     */
    private ChatRequest assemble(List<ToolSpecification> availableTools) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(instructions));
        messages.addAll(recent.subList(Math.max(0, recent.size() - settings.getRecentMessages()), recent.size()));
        messages.add(UserMessage.from(Json.stringify(planningInput())));
        tools.appendTo(messages);
        return ChatRequest.builder().modelName(modelName).messages(messages)
                .maxOutputTokens(budget.getOutput()).toolSpecifications(availableTools).build();
    }

    /**
     * 从最新工作副本重新生成规划输入，使工具查到的候选和试算结果在下一步可见。
     */
    private PlanningInput planningInput() {
        List<MemoryContextProjector.View> facts = MemoryContextProjector.project(
                state.getSummary().getMemory(), budget.getSummary(), budget::estimateTokenCountInText);
        return new PlanningInput(state.getExecution().getIntent().getRequest(), state.getTrip(),
                state.getPlan(), state.getTicket(), facts, history.getPending(), tools.completed(),
                supplementalEvidence(), state.getSearch().getFeedback(), userText);
    }

    /**
     * 工具回执已经提供了完整清单。只有对应批次被裁剪或内容变化时才补回候选和历史试算。
     * 检查点继续保存完整的 PlanSearch.Image，不能因缩短模型输入而失去恢复依据。
     */
    private SearchEvidence supplementalEvidence() {
        PlanSearch.Image search = state.getSearch().getImage();
        boolean needPlaces = !search.getAttractions().isEmpty()
                && !tools.containsReceipt(Json.stringify(new TripTools.AttractionOptions(search.getAttractions())));
        boolean needRates = !search.getHotels().isEmpty()
                && !tools.containsReceipt(Json.stringify(new TripTools.HotelOptions(search.getHotels())));
        List<TripEvaluation> trials = new ArrayList<>();
        for (TripEvaluation trial : search.getTrials()) {
            if (!trial.equals(state.getPlan()) && !tools.containsReceipt(Json.stringify(trial))) trials.add(trial);
        }
        if (!needPlaces && !needRates && trials.isEmpty()) return null;
        return new SearchEvidence(needPlaces ? search.getAttractions() : null,
                needRates ? search.getHotels() : null, trials.isEmpty() ? null : trials);
    }

    @Value
    private static class SearchEvidence implements JsonShape.NonNull {
        private List<Attraction> attractions;
        private List<HotelOffer> hotels;
        private List<TripEvaluation> trials;
    }
}
