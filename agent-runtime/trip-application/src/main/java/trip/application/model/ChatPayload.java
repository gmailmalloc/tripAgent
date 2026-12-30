package trip.application.model;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import trip.application.config.AgentSettings;
import trip.client.dto.CompletionRequest.*;
import trip.client.dto.CompletionRequest;
import trip.domain.shared.Immutable;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 LangChain4j 消息适配为客户端协议。预算估算和发送共用同一个请求模型。
 */
public final class ChatPayload {
    private ChatPayload() {}

    /**
     * 统一组装消息、工具声明、输出上限及模型选项。估算请求大小和实际发送都从这里取值。
     */
    public static CompletionRequest request(String model, ChatRequest request, AgentSettings settings) {
        List<Tool> tools = toolDefinitions(request.toolSpecifications());
        Option thinking = settings.disableThinking(model) ? new Option("disabled") : null;
        Option format = ResponseFormat.JSON.equals(request.responseFormat()) ? new Option("json_object") : null;
        return new CompletionRequest(model, messageList(request.messages()), true, tools, thinking, format,
                request.maxOutputTokens());
    }

    /**
     * 把当前允许的工具转为函数定义，意图提取等无工具请求省略此字段。
     */
    private static List<Tool> toolDefinitions(List<ToolSpecification> specifications) {
        if (specifications == null || specifications.isEmpty()) return null;
        List<Tool> definitions = new ArrayList<>();
        for (ToolSpecification specification : specifications)
            definitions.add(new Tool("function", specification.toJson()));
        return definitions;
    }

    public static List<Message> messageList(List<ChatMessage> messages) {
        List<Message> payload = new ArrayList<>();
        for (ChatMessage message : messages) payload.add(toMessage(message));
        return Immutable.list(payload);
    }

    /**
     * 按角色转换消息，工具回执通过调用 ID 与先前的模型请求对应。
     */
    private static Message toMessage(ChatMessage message) {
        if (message instanceof SystemMessage) return new TextMessage("system", ((SystemMessage) message).text());
        if (message instanceof UserMessage) return new TextMessage("user", ((UserMessage) message).singleText());
        if (message instanceof AiMessage) return assistantMessage((AiMessage) message);
        if (message instanceof ToolExecutionResultMessage) {
            ToolExecutionResultMessage result = (ToolExecutionResultMessage) message;
            return new ToolMessage("tool", result.id(), result.text());
        }
        throw new IllegalArgumentException("不支持的模型消息类型");
    }

    /**
     * 保留模型发出的每次工具调用及原始参数，便于下一次请求重建完整的调用顺序。
     */
    private static AssistantMessage assistantMessage(AiMessage assistant) {
        List<Call> calls = new ArrayList<>();
        if (assistant.hasToolExecutionRequests()) {
            for (ToolExecutionRequest call : assistant.toolExecutionRequests())
                calls.add(new Call(call.id(), "function", new Function(call.name(), call.arguments())));
        }
        return new AssistantMessage("assistant", assistant.text(), calls.isEmpty() ? null : calls);
    }
}
