package trip;

import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import trip.application.agent.ModelGateway.Response;
import trip.application.executor.TripChatExecutor;
import trip.application.model.ChatPayload;
import trip.client.dto.AgentEvent;
import trip.infrastructure.llm.ChatCompletions;
import trip.infrastructure.llm.ModelConfig;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;
import static trip.client.json.Json.stringify;

@Timeout(15)
class ChatCompletionsTest {
    private HttpServer upstream;
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();

    private ChatCompletions model(int status, String contentType, String body) throws Exception {
        if (upstream != null) upstream.stop(0);
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/v1/chat/completions", exchange -> {
            try {
                request.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
                byte[] bytes = body.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally {
                exchange.close();
            }
        });
        upstream.start();
        URI endpoint = URI.create("http://127.0.0.1:" + upstream.getAddress().getPort() + "/v1/chat/completions");
        return OfflineBeans.model(new ModelConfig(endpoint, "GLM-test", "fake-test-key"));
    }

    private static ChatRequest chat(ToolSpecification... tools) {
        return ChatRequest.builder().messages(UserMessage.from("成都")).toolSpecifications(tools).build();
    }

    @AfterEach
    void stop() {
        if (upstream != null) upstream.stop(0);
    }

    private static String chunk(Map<String, Object> part, String reason) {
        return "data: " + stringify(obj("choices", array(obj("delta", part, "finish_reason", reason)))) + "\n\n";
    }

    @Test
    void acceptsPrettyPrintedJsonAndOnlyReturnsPublicAssistantFields() throws Exception {
        ChatCompletions model = model(200, "application/json", "{\n" +
                "  \"id\": \"chatcmpl-private\",\n" +
                "  \"choices\": [{\n" +
                "    \"message\": {\"role\":\"assistant\",\"content\":\"已记下。\",\"reasoning_content\":\"内部内容\"},\n" +
                "    \"finish_reason\": \"stop\"\n" +
                "  }]\n" +
                "}\n");
        List<AgentEvent> events = new ArrayList<>();
        List<Object> messages = array(obj("role", "user", "content", "成都"));
        AiMessage result = model.complete(chat(), events::add);
        assertEquals(AiMessage.from("已记下。"), result);
        assertEquals(List.of(AgentEvent.delta("已记下。")), events);
        assertEquals("Bearer fake-test-key", auth.get());
        Map<String, Object> body = object(request.get());
        assertEquals(messages, body.get("messages"));
        assertEquals("disabled", at(body, "/thinking/type"));
        assertTrue(bool(body.get("stream")));
        assertFalse(body.containsKey("tools"));
        assertFalse(request.get().contains("fake-test-key"));
    }

    /**
     * 工具调用没有正文。第一段有效工具数据也必须计时，推理用量属于输出的一部分。
     */
    @Test
    void recordsOptionalUsageAndFirstToolResponse() throws Exception {
        String stream = "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n"
                + chunk(obj("tool_calls", array(obj("index", 0, "id", "t", "function",
                        obj("name", "check_tickets", "arguments", "{}")))), "tool_calls")
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":60,"
                + "\"completion_tokens_details\":{\"reasoning_tokens\":40}}}\n\n"
                + "data: [DONE]\n\n";
        ChatRequest intent = ChatRequest.builder().modelName("compact")
                .messages(UserMessage.from("查票")).build();
        Response reply = model(200, "text/event-stream", stream).exchange(intent, ignored -> {}, 10000);
        assertEquals("compact", object(request.get()).get("model"));
        assertNotNull(reply.getFirstTokenMillis());
        assertTrue(reply.getFirstTokenMillis() >= 0);
        assertEquals(40, reply.getUsage().getReasoningTokens().intValue());
        assertEquals(60, reply.getUsage().getOutputTokens());
    }

    @Test
    void preservesCompleteToolCallsWithoutStreamIndexes() throws Exception {
        ChatCompletions model = model(200, "application/json", "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{\"tool_calls\":[\n" +
                "  {\"id\":\"a\",\"type\":\"function\",\"function\":{\"name\":\"check_tickets\",\"arguments\":{}}},\n" +
                "  {\"id\":\"b\",\"type\":\"function\",\"function\":{\"name\":\"find_restaurants\",\"arguments\":{\"day\":2}}}\n" +
                "]}}]}\n");
        AiMessage reply = model.complete(chat(), e -> fail());
        assertEquals(2, reply.toolExecutionRequests().size());
        assertEquals("{}", reply.toolExecutionRequests().get(0).arguments());
        assertEquals(obj("day", 2), object(reply.toolExecutionRequests().get(1).arguments()));
    }

    @Test
    void streamsVisibleTextWithoutReasoningOrUsage() throws Exception {
        ChatCompletions model = model(200, "text/event-stream", ": heartbeat\n\n"
                + chunk(obj("reasoning_content", "私有推理"), null)
                + chunk(obj("content", "成都"), null) + chunk(obj("content", "两天"), "stop")
                + "data: {\"choices\":[],\"usage\":{\"total_tokens\":100}}\n\ndata: [DONE]\n\n");
        List<AgentEvent> events = new ArrayList<>();
        assertEquals(AiMessage.from("成都两天"), model.complete(chat(), events::add));
        assertEquals(List.of(AgentEvent.delta("成都"), AgentEvent.delta("两天")), events);
    }

    @Test
    void interleavedToolArgumentsStayOffTheVisibleStream() throws Exception {
        Map<String, Object> first = obj("index", 0, "id", "a", "type", "function",
                "function", obj("name", "find_restaurants", "arguments", "{\"day\":"));
        Map<String, Object> second = obj("index", 1, "id", "b", "type", "function",
                "function", obj("name", "search_hotels", "arguments", "{"));
        ChatCompletions model = model(200, "text/event-stream",
                chunk(obj("content", "我先看看"), null)
                + chunk(obj("tool_calls", array(first, second)), null)
                + chunk(obj("tool_calls", array(obj("index", 1, "function", obj("arguments", "}")),
                        obj("index", 0, "function", obj("arguments", "2,\"meal\":\"午餐\"}")))), null)
                + chunk(obj("content", "内部文字"), "tool_calls") + "data: [DONE]\n\n");
        List<AgentEvent> events = new ArrayList<>();
        List<Object> tools = array(obj("type", "function", "function", obj("name", "search_hotels")));
        AiMessage result = model.complete(chat(ToolSpecification.builder().name("search_hotels").build()), events::add);
        assertEquals(tools, object(request.get()).get("tools"));
        assertEquals(List.of(AgentEvent.delta("我先看看"), AgentEvent.clear()), events);
        assertNull(result.text());
        assertEquals(2, result.toolExecutionRequests().size());
        assertEquals("a", result.toolExecutionRequests().get(0).id());
        assertEquals("find_restaurants", result.toolExecutionRequests().get(0).name());
        assertEquals(obj("day", 2, "meal", "午餐"), object(result.toolExecutionRequests().get(0).arguments()));
        assertEquals("b", result.toolExecutionRequests().get(1).id());
        assertEquals("{}", result.toolExecutionRequests().get(1).arguments());
        assertFalse(result.toString().contains("内部文字"));
    }

    @Test
    void incompleteOrRejectedStreamNeverReturnsACommitReadyMessage() throws Exception {
        String partial = chunk(obj("content", "只返回了一半"), null);
        for (String end : List.of("", "data: {\"error\":{\"message\":\"网关私有内容\"}}\n\n",
                "data: {broken\n\n", chunk(obj(), "length"), chunk(obj(), "content_filter"),
                chunk(obj(), "sensitive"), chunk(obj(), "network_error"), chunk(obj(), "model_context_window_exceeded"))) {
            ChatCompletions model = model(200, "text/event-stream", partial + end + (end.isEmpty() ? "" : "data: [DONE]\n\n"));
            BizException error = assertThrows(BizException.class, () -> model.complete(chat(), e -> {}), end);
            assertEquals(502, error.getStatus());
            assertFalse(error.getMessage().contains("网关私有内容"));
        }
    }

    @Test
    void failedModelStreamCannotCommitPartialReply(@TempDir Path directory) throws Exception {
        ChatCompletions model = model(200, "text/event-stream", chunk(obj("content", "半条消息"), null)
                + chunk(obj(), "network_error") + "data: [DONE]\n\n");
        TripChatExecutor chatExecutor = (state, text, decision, emit) -> {
            model.complete(chat(), emit);
            return fail("异常响应不得提交");
        };
        try (WebTestServer runtime = new WebTestServer(directory.resolve("trips.db"), chatExecutor)) {
            runtime.start();
            String sessions = "http://127.0.0.1:" + runtime.port() + "/api/sessions";
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest create = HttpRequest.newBuilder(URI.create(sessions)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            Map<String, Object> before = object(client.send(create, HttpResponse.BodyHandlers.ofString()).body());
            String path = sessions + "/" + before.get("id");
            HttpRequest send = HttpRequest.newBuilder(URI.create(path + "/messages")).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(stringify(obj("version", 0, "text", "成都")))).build();
            String stream = client.send(send, HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(stream.contains("半条消息"));
            assertTrue(stream.contains("\"type\":\"error\""));
            assertFalse(stream.contains("\"type\":\"done\""));
            HttpRequest get = HttpRequest.newBuilder(URI.create(path)).GET().build();
            assertEquals(before, object(client.send(get, HttpResponse.BodyHandlers.ofString()).body()));
        }
    }

    @Test
    void httpErrorsNeverExposeBodyOrCredentials() throws Exception {
        for (int code : List.of(401, 403, 404, 429, 503)) {
            ChatCompletions model = model(code, "application/json", "{\"error\":\"fake-test-key 私有响应\"}");
            BizException error = assertThrows(BizException.class, () -> model.complete(chat(), e -> fail()));
            assertEquals(502, error.getStatus());
            assertTrue(error.getMessage().contains("HTTP " + code));
            assertFalse(error.getMessage().contains("fake-test-key"));
            assertFalse(error.getMessage().contains("私有响应"));
        }
    }

    @Test void providerUsageAndFailureClasses() throws Exception {
        ChatCompletions upstream = model(200, "text/event-stream", chunk(obj("content", "完成"), "stop")
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":45}}\n\ndata: [DONE]\n\n");
        Response response = upstream.exchange(chat(), e -> {}, 10000);
        assertEquals(123, response.getUsage().getInputTokens());
        assertEquals(45, response.getUsage().getOutputTokens());
        for (int code : List.of(401, 403, 404, 429, 500, 503)) {
            ChatCompletions client = model(code, "application/json", "private");
            BizException failure = assertThrows(BizException.class, () -> client.complete(chat(), e -> {}));
            assertEquals(code == 429 ? BizException.Kind.RATE_LIMIT :
                    code >= 500 ? BizException.Kind.TRANSIENT : BizException.Kind.CONFIGURATION, failure.getKind());
        }
    }

    @Test
    void typedPayloadPreservesNullsAndToolArgumentStrings() {
        ToolExecutionRequest call = ToolExecutionRequest.builder().id("a").name("check_tickets").arguments("{}").build();
        List<ChatMessage> history = List.of(AiMessage.from(call),
                ToolExecutionResultMessage.from((String) null, "check_tickets", "有票"));
        String expected = "[{\"role\":\"assistant\",\"content\":null,\"tool_calls\":["
                + "{\"id\":\"a\",\"type\":\"function\",\"function\":{\"name\":\"check_tickets\",\"arguments\":\"{}\"}}]},"
                + "{\"role\":\"tool\",\"tool_call_id\":null,\"content\":\"有票\"}]";
        assertEquals(expected, stringify(ChatPayload.messageList(history)));
        ChatRequest request = ChatRequest.builder().modelName("glm").messages(history).build();
        assertEquals(expected, stringify(ChatPayload.request("glm", request, OfflineBeans.settings()).getMessages()));
    }

    @Test
    void malformedOptionalUsageNeverReplacesValidCounts() throws Exception {
        String stream = chunk(obj("content", "完成"), "stop")
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":0}}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":\"1\",\"completion_tokens\":1}}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":9.1,\"completion_tokens\":0}}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":9000000000,\"completion_tokens\":1}}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":-1}}\n\n"
                + "data: [DONE]\n\n";
        Response response = model(200, "text/event-stream", stream).exchange(chat(), e -> {}, 10000);
        assertEquals(100, response.getUsage().getInputTokens());
        assertEquals(0, response.getUsage().getOutputTokens());
    }
}
