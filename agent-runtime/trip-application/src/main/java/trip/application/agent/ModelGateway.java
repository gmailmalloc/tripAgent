package trip.application.agent;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.AllArgsConstructor;
import lombok.Value;
import trip.client.dto.AgentEvent;

import java.util.function.Consumer;

/**
 * 一次模型请求的协议边界。调用次数、等待时限和重试由 {@link ModelInvoker} 统一管理。
 */
@FunctionalInterface
public interface ModelGateway {
    /**
     * 供应商返回的本次实际用量，区分输入和输出 Token。
     */
    @Value
    @AllArgsConstructor
    public static class Usage {
        private int inputTokens;
        private int outputTokens;
        private Integer reasoningTokens;

        public Usage(int inputTokens, int outputTokens) {
            this(inputTokens, outputTokens, null);
        }
    }

    /**
     * 模型答复可携带工具请求。网关未返回用量时，调用方使用本地估算。
     */
    @Value
    @AllArgsConstructor
    public static class Response {
        private AiMessage message;
        private Usage usage;

        /**
         * 从网关发起请求到首段可见正文或工具数据，非流式响应只能记录完整数据到达的时间。
         */
        private Long firstTokenMillis;

        public Response(AiMessage message, Usage usage) {
            this(message, usage, null);
        }
    }

    AiMessage complete(ChatRequest request, Consumer<AgentEvent> emit) throws Exception;

    /**
     * 允许网关按剩余时限发起请求并返回用量。默认实现只要求提供模型答复。
     */
    default Response exchange(ChatRequest request, Consumer<AgentEvent> emit, long timeoutMillis) throws Exception {
        return new Response(complete(request, emit), null);
    }
}
