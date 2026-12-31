package trip;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import trip.application.executor.ChatCmdExe;
import trip.application.executor.TripChatExecutor;
import trip.client.dto.AgentEvent;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot.State;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ExecutionStep;
import trip.client.json.Json;
import trip.domain.booking.BookingQuote;
import trip.domain.trip.Trip;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.Builder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;
import static trip.client.json.Json.stringify;

@Timeout(20)
class RuntimeServerTest {
    private static final String SESSIONS = "/api/sessions";
    @TempDir Path directory;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private WebTestServer server;

    private Path database() {
        return directory.resolve("history/trips.db");
    }

    private void start(TripChatExecutor chatExecutor) throws Exception {
        stop();
        server = new WebTestServer(database(), chatExecutor);
        server.start();
    }

    @AfterEach
    void stop() {
        if (server != null) server.close();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .timeout(Duration.ofSeconds(8));
    }

    private String send(String method, String path, Object body, int status) throws Exception {
        Builder request = request(path).header("Content-Type", "application/json; charset=utf-8")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() :
                        HttpRequest.BodyPublishers.ofString(stringify(body)));
        HttpResponse<String> result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, result.statusCode(), result.body());
        assertEquals("no-store", result.headers().firstValue("cache-control").orElseThrow());
        if (status >= 400) assertNotNull(at(object(result.body()), "/error"));
        return result.body();
    }

    private static Map<String, Object> with(Map<String, Object> original, String key, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(original);
        copy.put(key, value);
        return copy;
    }

    private Map<String, Object> get(String path) throws Exception {
        return object(send("GET", path, null, 200));
    }

    private String create() throws Exception {
        Map<String, Object> session = object(send("POST", SESSIONS, obj(), 200));
        assertEquals("新对话", session.get("title"));
        assertTrue(list(session.get("messages")).isEmpty());
        assertNull(at(session, "/quote"));
        assertNull(at(session, "/order"));
        assertEquals(0, session.get("version"));
        return SESSIONS + "/" + text(at(session, "/id"));
    }

    private List<Map<String, Object>> messages(String path, String text, int version) throws Exception {
        String raw = send("POST", path + "/messages", obj("text", text, "version", version), 200);
        return raw.lines().filter(line -> line.startsWith("data: ")).map(line -> object(line.substring(6))).toList();
    }

    /**
     * 以相同的杭州规划脚本对照。观察只能增加流式教学事件，不能额外请求模型或写入历史。
     */
    @Test
    void observationIsOptInAndNeverPartOfTheSession() throws Exception {
        HangzhouRecording.Turn turn = HangzhouRecording.turns().get(2);
        AtomicInteger requests = new AtomicInteger();
        start(OfflineBeans.chatWithPolicy((request, emit) ->
                turn.getSteps().get(requests.getAndIncrement() % turn.getSteps().size()).answer(), OfflineBeans.policy()));
        String path = create();
        String plain = send("POST", path + "/messages", obj("version", 0, "text", turn.getText()), 200);
        assertFalse(plain.contains("observation"));
        String observed = create();
        String stream = send("POST", observed + "/messages",
                obj("version", 0, "text", turn.getText(), "observe", true), 200);
        assertEquals(turn.getSteps().size() * 2, requests.get());
        assertEquals(at(get(path), "/messages/1/content"), at(get(observed), "/messages/1/content"));
        assertFalse(stringify(get(observed)).contains("observation"));
        int previous = -1;
        for (String phase : java.util.Arrays.asList("intent", "route", "model", "tools", "finish")) {
            int position = stream.indexOf("\"phase\":\"" + phase + "\"");
            assertTrue(position > previous, phase);
            previous = position;
        }
        assertTrue(stream.indexOf("\"type\":\"done\"") > previous);
        for (String line : stream.split("\n")) {
            if (!line.contains("\"type\":\"observation\"")) continue;
            assertFalse(line.contains("run_id") || line.contains("arguments") || line.contains("evidence"));
            assertFalse(line.contains(turn.getText()));
        }
    }

    private static AgentResult reply(String text) {
        return new AgentResult(AgentSnapshot.empty(), text, List.of());
    }

    @Test
    void streamThenRestartAndApproveExactlyOnce() throws Exception {
        AgentSnapshot original = TeachingScenario.planned();
        Trip trip = original.getState().getTrip();
        BookingQuote quote = TeachingScenario.quote(original);
        long expiresAt = quote.getExpiresAt();
        start((saved, text, decision, emit) -> {
            assertEquals(stringify(AgentSnapshot.empty()), stringify(saved));
            assertNull(decision);
            assertEquals("查票", text);
            emit.accept(AgentEvent.progress("查询中"));
            emit.accept(AgentEvent.delta("暂定"));
            emit.accept(AgentEvent.clear());
            emit.accept(AgentEvent.delta("剩余\n五分钟"));
            State state = new AgentSnapshot.State(trip, original.getState().getPlan(), original.getState().getTicket(), null,
                    List.of(new AgentSnapshot.HistoryMessage("ai", "内部信息")));
            return new AgentResult(new AgentSnapshot(state, quote), "剩余\n五分钟",
                    List.of(new ExecutionStep("查票", null, "有票")));
        });
        assertEquals(obj("ok", true), get("/api/health"));
        String path = create(), other = create();
        List<Map<String, Object>> events = messages(path, "  查票\n", 0);
        assertEquals(List.of("progress", "delta", "clear", "delta", "done"),
                events.stream().map(e -> e.get("type")).toList());
        assertEquals("剩余\n五分钟", events.get(3).get("text"));
        for (String field : List.of("user_id", "private-user", "内部信息", "snapshot", "tool_calls")) {
            assertFalse(json(events).contains(field));
        }
        assertEquals(Set.of("type", "session"), events.get(4).keySet());
        Map<String, Object> session = map(events.get(4).get("session"));
        assertEquals("杭州 · 3 天 · 2 人 · 2027-04-16", session.get("title"));
        assertEquals(session.get("quote"), session.get("pending"));
        assertEquals(640, at(session, "/pending/total_cny"));
        assertEquals(true, at(session, "/ticket/available"));
        assertEquals("查票", at(session, "/messages/0/content"));
        assertEquals("剩余\n五分钟", at(session, "/messages/1/content"));
        assertEquals("有票", at(session, "/messages/1/steps/0/result"));
        assertFalse(map(at(session, "/messages/0")).containsKey("steps"));
        assertTrue(list(get(other).get("messages")).isEmpty());
        Map<String, Object> index = get(SESSIONS);
        assertEquals(Set.of("sessions", "model"), index.keySet());
        assertEquals("离线模型", index.get("model"));
        assertEquals(2, list(index.get("sessions")).size());
        Map<String, Object> first = map(at(index, "/sessions/0"));
        assertEquals(4, first.size());
        for (String key : List.of("id", "title", "updated_at", "version")) assertEquals(at(session, "/" + key), at(first, "/" + key));

        Map<String, Object> approval = obj("quote_id", quote.getQuoteId(), "approved", true);
        start((saved, text, decision, emit) -> {
            assertEquals(expiresAt, saved.getPending().getExpiresAt());
            assertEquals(quote, saved.getPending());
            assertEquals(approval, fields(decision));
            assertEquals("确认", text);
            return OfflineBeans.bookingDecisions().execute(
                    OfflineBeans.context(saved,emit),text,decision);
        });
        assertEquals(session, get(path));
        String decision = path + "/decision";
        Map<String, Object> body = new LinkedHashMap<>(approval);
        body.put("version", 1);
        body.put("total_cny", 1);
        send("POST", decision, with(body, "approved", 1), 400);
        send("POST", decision, with(body, "version", 0), 409);
        send("POST", decision, with(body, "quote_id", "stale"), 409);
        send("POST", path + "/messages", obj("version", 1, "text", "确认"), 409);
        assertEquals(session, get(path));
        Map<String, Object> done = object(send("POST", decision, body, 200));
        assertEquals("CONFIRMED", at(done, "/order/status"));
        assertEquals("确认", at(done, "/messages/2/content"));
        assertFalse(map(at(done, "/messages/3")).containsKey("steps"));
        assertNull(at(done, "/pending"));
        assertEquals(session.get("quote"), done.get("quote"));
        assertEquals(2, done.get("version"));
        send("POST", decision, body, 409);
        send("POST", decision, with(body, "version", 2), 409);
        start((s, t, d, e) -> fail("读取和删除不应调用业务"));
        assertEquals(done, get(path));
        send("DELETE", path, obj("version", 1), 409);
        assertEquals(done, get(path));
        assertEquals("", send("DELETE", path, obj("version", 2), 204));
        send("GET", path, null, 404);
        assertEquals(0, get(other).get("version"));
    }

    @Test
    void onlySuccessfulTurnsArePersisted() throws Exception {
        start((saved, text, decision, emit) -> {
            if (text.equals("失败")) throw new RuntimeException("模型私有信息");
            return reply("答复");
        });
        String path = create();
        Map<String, Object> first = map(messages(path, "  第一\n\t条", 0).get(0).get("session"));
        assertEquals("第一 条", first.get("title"));
        Map<String, Object> failure = messages(path, "失败", 1).get(0);
        assertEquals("error", failure.get("type"));
        assertEquals(Set.of("type", "text"), failure.keySet());
        assertFalse(failure.toString().contains("模型私有信息"));
        assertEquals(first, get(path));
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database()); Statement sql = db.createStatement()) {
            sql.execute("CREATE TRIGGER fail BEFORE UPDATE ON sessions BEGIN SELECT RAISE(ABORT, '私有存储错误'); END");
            Map<String, Object> error = messages(path, "第二条", 1).get(0);
            assertEquals("error", error.get("type"));
            assertFalse(error.toString().contains("私有存储错误"));
            assertTrue(text(error.get("text")).contains("数据库"));
            assertEquals(first, get(path));
            sql.execute("DROP TRIGGER fail");
        }
        Map<String, Object> retry = map(messages(path, "重试", 1).get(0).get("session"));
        assertEquals(2, retry.get("version"));
        assertEquals(4, list(retry.get("messages")).size());
        assertEquals("重试", at(retry, "/messages/2/content"));
        send("POST", path + "/messages", obj("text", "重试", "version", 1), 409);
    }

    @Test
    void staleCalculationCannotOverwriteAnotherSqliteWriter() throws Exception {
        start((saved, text, decision, emit) -> {
            try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database()); Statement sql = db.createStatement()) {
                assertEquals(1, sql.executeUpdate("UPDATE sessions SET version = 1, title = '另一写入' WHERE version = 0"));
            }
            return reply("旧版本结果");
        });
        String path = create();
        Map<String, Object> failure = messages(path, "旧版本输入", 0).get(0);
        assertEquals("error", failure.get("type"));
        assertTrue(text(failure.get("text")).contains("对话已变更"));
        Map<String, Object> session = get(path);
        assertEquals("另一写入", session.get("title"));
        assertEquals(1, session.get("version"));
        assertTrue(list(session.get("messages")).isEmpty());
    }

    @Test
    void runningTurnStreamsImmediatelyAndDisconnectReleasesSession() throws Exception {
        CountDownLatch aborted = new CountDownLatch(1);
        start((saved, text, decision, emit) -> {
            if (text.equals("等待")) {
                emit.accept(AgentEvent.progress("等待"));
                try {
                    new CountDownLatch(1).await();
                } finally {
                    aborted.countDown();
                }
            }
            return reply("完成");
        });
        String path = create(), other = create();
        HttpRequest pending = request(path + "/messages").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"version\":0,\"text\":\"等待\"}")).build();
        HttpResponse<InputStream> response = http.send(pending, HttpResponse.BodyHandlers.ofInputStream());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("text/event-stream"));
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), UTF_8))) {
            assertTrue(reader.readLine().contains("等待"));
            send("POST", path + "/messages", obj(), 409);
            send("POST", path + "/decision", obj(), 409);
            send("DELETE", path, null, 409);
            assertTrue(list(get(path).get("messages")).isEmpty());
            assertEquals("done", messages(other, "另一会话", 0).get(0).get("type"));
        }
        assertTrue(aborted.await(6, TimeUnit.SECONDS));
        assertTrue(list(get(path).get("messages")).isEmpty());
        assertEquals(1, at(messages(path, "重试", 0).get(0), "/session/version"));
    }

    @Test
    void rejectsInvalidRequestsBeforeCallingHandler() throws Exception {
        start((s, t, d, e) -> fail("无效请求不应调用业务"));
        String path = create() + "/messages";
        send("GET", "/api/admin", null, 404);
        send("GET", SESSIONS + "/%3Fbad", null, 400);
        send("POST", "/api/health", obj(), 405);
        for (Object invalid : List.of(array(), obj("version", false, "text", "a"),
                obj("version", 0.0, "text", "a"), obj("version", 0, "text", "  "))) {
            send("POST", path, invalid, 400);
        }
        send("POST", path, obj("version", 0, "text", "a".repeat(1024 * 1024)), 413);
        HttpRequest invalidJson = request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}{}")).build();
        assertEquals(400, http.send(invalidJson, HttpResponse.BodyHandlers.discarding()).statusCode());
        HttpRequest missingType = request(path).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertEquals(415, http.send(missingType, HttpResponse.BodyHandlers.discarding()).statusCode());
        for (String[] header : List.of(new String[]{"Origin", "http://127.0.0.1:1234"},
                new String[]{"Origin", "null"}, new String[]{"Sec-Fetch-Site", "cross-site"})) {
            HttpRequest request = request(SESSIONS).header(header[0], header[1]).GET().build();
            assertEquals(403, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write("GET /api/health HTTP/1.1\r\nHost: example.org\r\n\r\n".getBytes(UTF_8));
            assertTrue(new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8)).readLine().contains("400"));
        }
    }

    @Test void recoverOnlyMatchingRequestOrDiscardWithoutChangingSession() throws Exception {
        AtomicInteger modelCalls = new java.util.concurrent.atomic.AtomicInteger();
        ChatCmdExe chatExecutor = OfflineBeans.chat((request, emit) -> {
            if (modelCalls.incrementAndGet()==1) throw new BizException(502, "测试模型暂不可用");
            return dev.langchain4j.data.message.AiMessage.from("{\"type\":\"QUERY\",\"queries\":[\"TOTAL\"]}");
        }, OfflineBeans.travel(OfflineBeans.policy()::check), trip.application.agent.ContextBudgetManager.defaults());
        start(chatExecutor);
        String path = create();
        Map<String, Object> original = get(path);
        List<Map<String, Object>> events = messages(path,"预算多少？",0);
        assertEquals("error",events.get(events.size()-1).get("type"));
        assertEquals(original,get(path));
        Map<String, Object> run = get(path+"/run");
        assertEquals(Set.of("run_id", "text", "status"), run.keySet());
        assertEquals("预算多少？", run.get("text"));
        assertEquals("FAILED",run.get("status"));
        String id = text(at(run, "/run_id"));
        assertFalse(id.isBlank());
        send("DELETE",path+"/run",obj("version",0,"run_id","wrong"),409);
        send("POST",path+"/messages",obj("version",0,"run_id",id,"text","其他内容"),409);
        start(chatExecutor);
        assertEquals(id,get(path+"/run").get("run_id"));
        Map<String, Object> request=obj("version",0,"run_id",id,"text","预算多少？");
        String reply=send("POST",path+"/messages",request,200);
        assertTrue(reply.contains("正在恢复"));
        assertEquals(1,get(path).get("version"));
        assertTrue(get(path+"/run").isEmpty());
        send("POST",path+"/messages",request,409);
        assertEquals(2,modelCalls.get());

        modelCalls.set(0);
        messages(path,"预算多少？",1);
        Map<String, Object> pending=get(path+"/run");
        send("DELETE",path+"/run",obj("version",1,"run_id",pending.get("run_id")),204);
        assertEquals(1,get(path).get("version"));
        assertTrue(get(path+"/run").isEmpty());
    }
}
