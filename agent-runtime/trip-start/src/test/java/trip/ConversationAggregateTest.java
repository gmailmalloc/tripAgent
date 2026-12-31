package trip;

import org.junit.jupiter.api.Test;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ConversationSummary;
import trip.client.dto.ExecutionStep;
import trip.client.json.Json;
import trip.domain.conversation.ChatSession;
import trip.domain.memory.MemoryFact;
import trip.domain.memory.MemoryOperation;
import trip.domain.memory.MemoryPatch;
import trip.domain.memory.MemorySnapshot;
import trip.domain.trip.Trip;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class ConversationAggregateTest {
    @Test
    void displayMessagesCompareRoleContentTimestampAndOrderedSteps() {
        ChatSession.Step query = new ChatSession.Step("查票", Collections.singletonList("check_tickets"), "可售");
        ChatSession.Step price = new ChatSession.Step("试算", null, "640 元");
        List<ChatSession.Step> steps = Arrays.asList(query, price);
        ChatSession.Message message = new ChatSession.Message("assistant", "已核实", 2.5, steps);
        ChatSession.Message copy = new ChatSession.Message("assistant", "已核实", 2.5, Arrays.asList(
                new ChatSession.Step("查票", Collections.singletonList("check_tickets"), "可售"),
                new ChatSession.Step("试算", null, "640 元")));

        assertEquals(message, copy);
        assertEquals(copy, message);
        assertEquals(message.hashCode(), copy.hashCode());
        assertTrue(new HashSet<>(Collections.singleton(message)).contains(copy));
        assertNotEquals(message, new ChatSession.Message("user", "已核实", 2.5, steps));
        assertNotEquals(message, new ChatSession.Message("assistant", "未核实", 2.5, steps));
        assertNotEquals(message, new ChatSession.Message("assistant", "已核实", 2.6, steps));
        assertNotEquals(message, new ChatSession.Message("assistant", "已核实", 2.5, Arrays.asList(price, query)));
        assertEquals(new ChatSession.Message("user", "杭州", 1, null),
                new ChatSession.Message("user", "杭州", 1, Collections.emptyList()));
    }

    @Test
    void historyMessagesIncludeTheMemoryExtractionFlagInTheirValue() {
        ChatSession.HistoryMessage message = new ChatSession.HistoryMessage("human", "杭州");
        ChatSession.HistoryMessage copy = new ChatSession.HistoryMessage("human", "杭州", false);
        assertEquals(message, copy);
        assertEquals(copy, message);
        assertEquals(message.hashCode(), copy.hashCode());
        assertTrue(new HashSet<>(Collections.singleton(message)).contains(copy));
        assertNotEquals(message, new ChatSession.HistoryMessage("ai", "杭州"));
        assertNotEquals(message, new ChatSession.HistoryMessage("human", "苏州"));
        assertNotEquals(message, new ChatSession.HistoryMessage("human", "杭州", true));
        assertNotEquals(message, new ChatSession.Message("human", "杭州", 1, null));
    }

    @Test void appendPreservesViewsAndVersionWithNoOtherAggregatePayload() {
        ChatSession root = ChatSession.create("talk-1", 2.0);
        trip.client.dto.ChatSession view = trip.client.dto.ChatSession.from(root, AgentSnapshot.empty(), null, 4, 7);
        List<AgentSnapshot.HistoryMessage> history = Arrays.asList(
                new AgentSnapshot.HistoryMessage("human", "杭州"),
                new AgentSnapshot.HistoryMessage("ai", "已记下"));
        MemoryFact fact = new MemoryFact("f", 1, "我", "兴趣", "茶文化", "茶文化", 1, true);
        ConversationSummary summary = ConversationSummary.empty(0).advance(2,
                new MemorySnapshot(1, Collections.singletonList(fact)));
        AgentSnapshot snapshot = new AgentSnapshot(
                new AgentSnapshot.State(Trip.empty(), null, null, null, history, summary), null);
        AgentResult answer = new AgentResult(snapshot, "已记下",
                Collections.singletonList(new ExecutionStep("记录偏好", null, "完成")));

        trip.client.dto.ChatSession next = view.next("杭州", 3.0, 4.0, answer);
        assertEquals(0, root.getVersion());
        assertTrue(root.getMessages().isEmpty());
        assertEquals(1, next.getVersion());
        assertEquals(4, next.getTripStorageVersion());
        assertEquals(7, next.getBookingStorageVersion());
        assertEquals("杭州", next.getTitle());
        assertEquals(2, next.getMessages().size());
        assertEquals("完成", next.getMessages().get(1).getSteps().get(0).getResult());
        assertFalse(Json.stringify(next).contains("storage_version"));
        trip.client.dto.ChatSession reloaded = Json.read(Json.stringify(next), trip.client.dto.ChatSession.class);
        assertEquals(next.getMessages(), reloaded.getMessages());
        assertEquals(next.getSnapshot().getState().getSummary(), reloaded.getSnapshot().getState().getSummary());

        ChatSession projected = next.conversation("trip-1", "booking-1");
        Map<String, Object> row = fields(projected);
        for (String key : Arrays.asList("snapshot", "trip", "plan", "ticket", "order", "quote", "pending")) {
            assertFalse(row.containsKey(key), key);
        }
        ChatSession saved = Json.read(json(row), ChatSession.class);
        assertEquals(projected.getMessages(), saved.getMessages());
        assertEquals(projected.getHistory(), saved.getHistory());
        assertEquals("trip-1", saved.getTripId());
        assertEquals("booking-1", saved.getQuoteId());
        assertEquals(2, saved.getSummary().getCoveredMessages());
        assertEquals("茶文化", saved.getSummary().getMemory().getFacts().get(0).getValue());
        assertEquals("ai", saved.getHistory().get(1).getRole());
        assertEquals("完成", saved.getMessages().get(1).getSteps().get(0).getResult());
        assertThrows(UnsupportedOperationException.class, () -> saved.getMessages().clear());
        assertThrows(BizException.class, () -> saved.withHeader("another-session", "其他", 1, 3.0));
        ChatSession restored = saved.withHeader("talk-1", "新标题", 2, 4.5);
        assertEquals("新标题", restored.getTitle());
        assertEquals(2, restored.getVersion());
        assertEquals(4.5, restored.getUpdatedAt());
    }


    @Test
    void aNewerSummaryCannotEraseOrResurrectWithdrawnPreferences() {
        ChatSession root = ChatSession.create("session", 0);
        String text = "妈妈喜欢清淡";
        MemoryOperation add = new MemoryOperation(MemoryOperation.Action.ADD, "妈妈", "口味", "清淡",
                null, null, text, 1);
        MemorySnapshot initial = root.getSummary().proposePreferences(
                new MemoryPatch(Collections.singletonList(add)), text, 1);
        assertTrue(root.getSummary().getMemory().getFacts().isEmpty());
        ChatSession first = append(root, text, initial);
        MemoryFact original = initial.getFacts().get(0);
        MemoryOperation delete = new MemoryOperation(MemoryOperation.Action.DELETE, null, null, null,
                original.getId(), original.getVersion(), "忘掉", 3);
        MemorySnapshot withdrawn = first.getSummary().proposePreferences(
                new MemoryPatch(Collections.singletonList(delete)), "忘掉", 3);
        ChatSession second = append(first, "忘掉", withdrawn);
        assertFalse(second.getSummary().getMemory().getFacts().get(0).isActive());
        assertThrows(BizException.class, () -> append(second, "继续", new MemorySnapshot(3, initial.getFacts())));
        assertThrows(BizException.class, () -> append(second, "继续", new MemorySnapshot(3, Collections.emptyList())));
        assertSame(withdrawn, second.getSummary().consolidatePreferences(
                new MemoryPatch(Collections.singletonList(add)), Collections.singletonMap(1, text)));
    }

    private ChatSession append(ChatSession session, String text, MemorySnapshot facts) {
        List<ChatSession.HistoryMessage> history = new ArrayList<>(session.getHistory());
        history.add(new ChatSession.HistoryMessage("human", text));
        history.add(new ChatSession.HistoryMessage("ai", "已处理"));
        return session.appendTurn(new ChatSession.Message("user", text, 1, null),
                new ChatSession.Message("assistant", "已处理", 2, null), null, history,
                new ChatSession.Summary(0, facts, false, 0), null, null);
    }
}
