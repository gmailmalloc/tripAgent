package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import lombok.Value;
import trip.client.json.ChatJson;
import trip.domain.shared.Immutable;

import java.beans.ConstructorProperties;
import java.util.List;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

/**
 * 模型预算估算和 HTTP 发送使用同一份请求。工具调用消息即使没有正文也要携带 content。
 */
@Value
public class CompletionRequest {
    private String model;

    /**
     * 按对话顺序组织的消息，工具请求与对应回执必须保留配对关系。
     */
    private List<Message> messages;
    private boolean stream;

    /**
     * 本次允许模型选择的函数声明，意图识别和摘要等无工具请求可以省略。
     */
    @JsonInclude(NON_NULL)
    private List<Tool> tools;

    /**
     * 按模型配置选择是否显式关闭思考模式。
     */
    @JsonInclude(NON_NULL)
    private Option thinking;

    /**
     * 意图和摘要请求可指定结构化响应格式。
     */
    @JsonInclude(NON_NULL)
    private Option responseFormat;

    /**
     * 本次请求允许生成的最大 Token 数。模型调用方可按整轮剩余额度进一步收紧。
     */
    @JsonInclude(NON_NULL)
    private Integer maxTokens;

    @ConstructorProperties({"model", "messages", "stream", "tools", "thinking", "responseFormat", "maxTokens"})
    public CompletionRequest(String model, List<Message> messages, boolean stream, List<Tool> tools,
                             Option thinking, Option responseFormat, Integer maxTokens) {
        this.model = model;
        this.messages = Immutable.list(messages);
        this.stream = stream;
        this.tools = tools == null ? null : Immutable.list(tools);
        this.thinking = thinking;
        this.responseFormat = responseFormat;
        this.maxTokens = maxTokens;
    }

    @Value
    public static class Option {
        private String type;
    }

    /**
     * 向模型声明一个可调用的函数及其参数结构。
     */
    @Value
    public static class Tool {
        private String type;

        /**
         * SDK 提供的完整函数声明。嵌套参数可能是任意 JSON Schema。
         */
        @JsonSerialize(using = ChatJson.ToolSchema.class)
        private String function;
    }

    /**
     * 模型请求中的消息契约，按角色区分普通文本、模型发出的动作和工具回执。
     */
    public interface Message {
        String getRole();
        String getContent();
    }

    @Value
    public static class TextMessage implements Message {
        private String role;
        private String content;
    }

    /**
     * 上一轮模型输出。包含工具请求时，即使正文为空也保留 content 字段。
     */
    @Value
    public static class AssistantMessage implements Message {
        private String role;
        private String content;
        @JsonInclude(NON_NULL)
        private List<Call> toolCalls;

        @ConstructorProperties({"role", "content", "toolCalls"})
        public AssistantMessage(String role, String content, List<Call> toolCalls) {
            this.role = role;
            this.content = content;
            this.toolCalls = toolCalls == null ? null : Immutable.list(toolCalls);
        }
    }

    /**
     * 程序执行工具后追加的观察结果，下一次规划时供模型读取。
     */
    @Value
    public static class ToolMessage implements Message {
        private String role;

        /**
         * 指向先前模型消息中对应的调用编号，保证批量调用时结果能一一匹配。
         */
        private String toolCallId;
        private String content;
    }

    /**
     * 一次工具请求，保存模型分配的编号和函数参数，便于后续回填结果。
     */
    @Value
    public static class Call {
        private String id;
        private String type;
        private Function function;
    }

    @Value
    public static class Function {
        private String name;

        /**
         * 按协议携带原始参数字符串，具体业务类型由工具绑定决定。
         */
        private String arguments;
    }
}
