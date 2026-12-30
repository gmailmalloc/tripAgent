package trip.application.agent;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.Value;
import trip.application.config.AgentSettings;
import trip.application.model.ChatPayload;
import trip.client.json.Json;
import trip.client.json.JsonShape;

import java.beans.ConstructorProperties;
import java.util.List;
import java.util.Properties;

/**
 * 应用侧软窗口。CL100K 只作本地估计，GLM 的准确计数以供应商 usage 为准。
 */
@Value
public class ContextBudgetManager implements TokenCountEstimator, JsonShape.FieldsOnly {
    /**
     * 一次模型请求的上下文总容量，单位为 Token。
     */
    private int capacity;

    /**
     * 为本次生成预留的输出空间，执行额度不足时还会进一步收紧。
     */
    private int output;

    /**
     * 为本地估算与实际分词差异保留的余量。
     */
    private int margin;

    /**
     * 筛选近期对话时可使用的 Token 数。
     */
    private int history;

    /**
     * 保留工具请求和回执的目标上限，最新批次必须成组保留。
     */
    private int tools;

    /**
     * 向模型投放已提取偏好事实时的 Token 上限。
     */
    private int summary;

    private static final Encoding TOKENIZER = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    @ConstructorProperties({"capacity", "output", "margin", "history", "tools", "summary"})
    public ContextBudgetManager(int capacity, int output, int margin, int history, int tools, int summary) {
        if (output < 1 || margin < 0 || history < 1 || tools < 1 || summary < 1
                || (long) capacity <= (long) output + margin) throw new IllegalArgumentException("上下文预算无效");
        this.capacity = capacity;
        this.output = output;
        this.margin = margin;
        this.history = history;
        this.tools = tools;
        this.summary = summary;
    }

    private static class Defaults {
        static final ContextBudgetManager VALUE = loadDefaults();
    }

    public static ContextBudgetManager defaults() { return Defaults.VALUE; }

    private static ContextBudgetManager loadDefaults() {
        Properties values = AgentSettings.executionDefaults();
        return new ContextBudgetManager(Integer.parseInt(values.getProperty("default.context.capacity")),
                Integer.parseInt(values.getProperty("default.context.output")),
                Integer.parseInt(values.getProperty("trip.budget.margin")),
                Integer.parseInt(values.getProperty("trip.budget.history")),
                Integer.parseInt(values.getProperty("trip.budget.tools")),
                Integer.parseInt(values.getProperty("trip.budget.summary")));
    }

    /**
     * 从窗口容量中扣除预留输出和安全余量，得到单次请求的输入上限。
     */
    public int getInputLimit() { return capacity - output - margin; }

    /**
     * 把 tools、调用参数、消息外层 JSON 一起估算。额外留出聊天模板开销。
     */
    public int estimateRequest(ChatRequest request, AgentSettings settings) {
        return estimateTokenCountInText(Json.stringify(ChatPayload.request(request.modelName(), request, settings))) + settings.getMessageOverhead();
    }

    @Override public int estimateTokenCountInText(String text) {
        return TOKENIZER.countTokensOrdinary(text);
    }

    @Override public int estimateTokenCountInMessage(ChatMessage message) {
        return estimateTokenCountInText(Json.stringify(ChatPayload.messageList(List.of(message))));
    }

    @Override public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
        int sum = 0;
        for (ChatMessage message : messages) sum = Math.addExact(sum, estimateTokenCountInMessage(message));
        return sum;
    }
}
