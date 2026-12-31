package trip.infrastructure.llm;

import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest.Builder;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ExecutionBudget;
import trip.application.agent.ModelInvoker;
import trip.application.config.AgentSettings;
import trip.application.intent.IntentProposal;
import trip.application.port.IntentModelGateway;
import trip.application.port.ModelOptions;
import trip.client.json.Json;

/**
 * 意图提取不提供工具、不向 SSE 输出内部 JSON，与执行阶段共用模型配置。
 */
@Component("intentModel")
public class LangChain4jIntentGateway implements IntentModelGateway {
    /**
     * 通过统一模型入口执行请求，和规划、历史摘要共享本轮额度。
     */
    @Resource
    private ModelInvoker modelInvoker;

    /**
     * 控制意图请求的完整输入大小和单次输出上限。
     */
    @Resource
    private ContextBudgetManager budget;

    /**
     * 提供模型名称和意图提取的 JSON 输出开关。
     */
    @Resource
    private ModelOptions options;

    /**
     * 提供意图阶段单独设置的输出上限和请求估算参数。
     */
    @Resource
    private AgentSettings settings;

    public boolean isJsonMode() { return options.isIntentJson(); }

    /**
     * 先检查请求窗口，再通过 {@link ModelInvoker#invoke} 提取意图。拒绝工具请求，只把可解析的提案交给应用层校验。
     */
    @Override
    public IntentProposal recognize(String instructions, String input, boolean correction, ExecutionBudget resources) throws Exception {
        ChatRequest request = intentRequest(instructions, input, correction);
        if (budget.estimateRequest(request, settings) > budget.getInputLimit())
            throw new BizException(413, "意图输入超过上下文预算，请分次说明。", BizException.Kind.INPUT_LIMIT);
        AiMessage response = modelInvoker.invoke(request, resources, ModelInvoker.Stage.INTENT);
        if (response.hasToolExecutionRequests() || response.text() == null)
            throw new BizException("仅返回意图 JSON，不能执行工具。");
        return decode(response.text(), input);
    }

    /**
     * 仅附带系统指令和结构化输入，输出额度取意图阶段与模型窗口两者的较小值。
     */
    private ChatRequest intentRequest(String instructions, String input, boolean correction) {
        /*
         * 只有显式配置时才缩短首次抽取。纠错回到意图和上下文上限，仍受整轮剩余额度限制。
         */
        int limit = Math.min(settings.getIntentOutput(), budget.getOutput());
        if (!correction) limit = options.limit(options.getIntentInitialOutput(), limit);
        Builder builder = ChatRequest.builder().modelName(options.getIntentModel())
                .messages(SystemMessage.from(instructions), UserMessage.from(input))
                .maxOutputTokens(limit);
        if (isJsonMode()) builder.responseFormat(ResponseFormat.JSON);
        return builder.build();
    }

    /**
     * 将模型正文解析成意图提案，是否有权修改行程由后续授权校验决定。
     */
    static IntentProposal decode(String response, String input) {
        return Json.readModelOutput(response, IntentProposal.class);
    }
}
