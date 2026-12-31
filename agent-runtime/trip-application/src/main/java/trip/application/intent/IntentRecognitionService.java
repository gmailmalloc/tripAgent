package trip.application.intent;

import jakarta.annotation.Resource;
import lombok.Value;
import org.springframework.stereotype.Service;
import trip.application.agent.AgentContext;
import trip.application.agent.ContextBudgetManager;
import trip.application.config.AgentPrompts;
import trip.application.config.AgentSettings;
import trip.application.memory.MemoryContextProjector;
import trip.application.port.IntentModelGateway;
import trip.client.dto.AgentSnapshot.HistoryMessage;
import trip.client.json.Json;
import trip.client.json.JsonShape;
import trip.domain.trip.Trip;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 一次无工具的结构化抽取。Java 校验后才允许路由器使用。
 */
@Service
public class IntentRecognitionService {
    /**
     * 提供业务时区、近期消息条数和每条原文摘录的长度限制。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 为提取意图提供独立的系统指令。
     */
    @Resource
    private AgentPrompts prompts;

    /**
     * 只发起一次意图提取，是否需要携带纠错提示再次提取由执行图决定。
     */
    @Resource
    private IntentModelGateway gateway;

    /**
     * 控制已知偏好在意图请求中占用的上下文空间。
     */
    @Resource
    private ContextBudgetManager budget;

    /**
     * 结合原文和当前状态检查模型提案，生成可用于路由的候选值。
     */
    @Resource
    private IntentValidator validator;

    /**
     * 意图模型接收的上下文。历史和偏好帮助理解指代，本轮变更的授权依据仍取自当前原文。
     */
    @Value
    private static class Input implements JsonShape.NonNull {
        private LocalDate today;
        private Trip trip;
        private List<String> history;

        /**
         * 尚未完成摘要的旧消息，按来源编号保留原文。
         */
        private Map<Integer,String> pendingHistory;
        private List<MemoryContextProjector.View> facts;
        private String currentHotelTier;
        private List<String> hotelTiers;
        private List<String> diningOptions;
        private String user;

        /**
         * 上一次提取或校验失败的提示，首次请求时为空。
         */
        private String correction;
    }

    /**
     * 把用户输入与现有状态交给模型，返回尚未校验的提案。这一步不修改行程。
     */
    public IntentProposal recognizeOnce(AgentContext state, String text, Map<Integer,String> pending, String correction)
            throws Exception {
        Input input = buildInput(state, text, pending, correction);
        return gateway.recognize(prompts.getIntent(), Json.stringify(input), correction != null, state.getResources());
    }

    /**
     * 组装当天日期、近期对话、记忆与业务允许值，供模型解析相对日期和省略的信息。
     */
    private Input buildInput(AgentContext state, String text, Map<Integer,String> pending, String correction) {
        List<String> recent = recentMessages(state.getHistory());
        return new Input(LocalDate.now(settings.getZone()), state.getTrip(), recent, pending,
                MemoryContextProjector.project(state.getSummary().getMemory(), budget.getSummary(),
                        budget::estimateTokenCountInText),
                state.getPlan() == null || state.getPlan().getHotelTier() == null
                        ? null : state.getPlan().getHotelTier().getValue(),
                state.getPolicy().getHotels().stream().map(rate -> rate.getTier().getValue()).toList(),
                state.getPolicy().getDiningOptions(), text, correction);
    }

    /**
     * 取最近若干条消息并逐条截短，限制意图识别请求中的历史长度。
     */
    private List<String> recentMessages(List<HistoryMessage> rows) {
        int start = Math.max(0, rows.size() - settings.getRecentMessages());
        return rows.subList(start, rows.size()).stream().map(HistoryMessage::getContent)
                .map(content -> content.substring(0, Math.min(settings.getExcerptChars(), content.length()))).toList();
    }

    /**
     * 由路由节点单独调用，保证提取和校验可以在不同检查点之间恢复。
     */
    public ValidatedIntent validate(IntentProposal proposal, AgentContext context, String text) {
        return validator.validate(proposal, context, text);
    }
}
