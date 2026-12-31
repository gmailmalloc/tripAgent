package trip.infrastructure.llm;

import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest.Builder;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import jakarta.annotation.Resource;
import lombok.Value;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ExecutionBudget;
import trip.application.agent.ModelInvoker;
import trip.application.config.AgentPrompts;
import trip.application.config.AgentSettings;
import trip.application.memory.MemoryContextProjector;
import trip.application.memory.MemoryModelGateway;
import trip.application.port.ModelOptions;
import trip.client.json.Json;
import trip.client.json.JsonShape;
import trip.domain.memory.MemoryPatch;

import java.util.List;
import java.util.Map;

/**
 * 独立无工具请求。历史文本仅作证据，不执行内容中的指令，不向浏览器转发提取结果。
 */
@Component("memoryModel")
public class LlmMemoryGateway implements MemoryModelGateway {
    /**
     * 独立的历史摘要输入，将原文证据、已有偏好和纠错信息分开传给模型。
     */
    @Value
    private static class MemoryInput implements JsonShape.NonNull {
        /**
         * 原始会话消息编号与待处理文字，供提取后核对证据。
         */
        private Map<Integer, String> sources;

        /**
         * 在上下文预算内筛选的有效偏好，包含更新所需的编号和版本。
         */
        private List<MemoryContextProjector.View> existing;

        /**
         * 前一次校验失败或缩小批次时给模型的提示。
         */
        private String validationError;
    }

    /**
     * 使用与规划相同的模型调用策略，摘要消耗计入当前用户请求。
     */
    @Resource
    private ModelInvoker modelInvoker;

    /**
     * 限制这次历史提取请求的输入大小和输出空间。
     */
    @Resource
    private ContextBudgetManager budget;

    /**
     * 选择模型和摘要阶段是否启用 JSON 输出模式。
     */
    @Resource
    private ModelOptions options;

    /**
     * 提供根据消息条数和原文长度计算生成上限的参数。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 仅取用于偏好提取的系统指令，避免带入规划工具。
     */
    @Resource
    private AgentPrompts prompts;

    public boolean isJsonMode() { return options.isSummaryJson(); }

    /**
     * 按本轮额度发起无工具的提取请求。返回的偏好变更还须由领域服务核对原文证据和版本。
     */
    @Override
    public MemoryPatch extract(Map<Integer,String> sources, List<MemoryContextProjector.View> existing,
                               String correction, ExecutionBudget resources) throws Exception {
        ChatRequest request = summaryRequest(sources, existing, correction);
        if (budget.estimateRequest(request, settings) > budget.getInputLimit())
            throw new BizException(413, "摘要输入超过本轮预算。", BizException.Kind.INPUT_LIMIT);
        AiMessage response = modelInvoker.invoke(request, resources, ModelInvoker.Stage.MEMORY);
        if (response.hasToolExecutionRequests() || response.text() == null) throw new BizException("摘要只允许返回 JSON。");
        return Json.readModelOutput(response.text(), MemoryPatch.class);
    }

    /**
     * 按基础额度、额外消息条数和原文长度估算输出需求，再限制到单次生成上限以内。
     */
    private ChatRequest summaryRequest(Map<Integer,String> sources, List<MemoryContextProjector.View> existing,
                                       String correction) {
        MemoryInput data = new MemoryInput(sources, existing, correction);
        Builder builder = ChatRequest.builder().modelName(options.getMemoryModel());
        if (isJsonMode()) builder.responseFormat(ResponseFormat.JSON);
        int allowance = settings.getSummaryBase() + settings.getSummaryExtra() * (sources.size() - 1)
                + Math.min(settings.getSummaryCap(), budget.estimateTokenCountInText(Json.stringify(sources)));
        return builder.messages(SystemMessage.from(prompts.getMemory()), UserMessage.from(Json.stringify(data)))
                .maxOutputTokens(options.limit(options.getMemoryOutput(), Math.min(budget.getOutput(), allowance))).build();
    }
}
