package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import trip.application.agent.AgentContext;
import trip.application.agent.AgentLoop.Decision;
import trip.application.agent.AgentLoop;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ContextManager;
import trip.application.agent.ExecutionBudget.Stop;
import trip.application.config.AgentLoopProperties;
import trip.application.graph.ActionData;
import trip.application.intent.IntentProposal;
import trip.application.intent.IntentValidator;
import trip.application.routing.ExecutionRouter;
import trip.client.dto.AgentEvent;
import trip.client.json.Json;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static trip.client.api.ToolContract.EVALUATE_ITINERARY;
import static trip.client.api.ToolContract.FIND_RESTAURANTS;

class AgentLoopDecisionTest {
    private final AgentLoopProperties limits = OfflineBeans.settings().getLoop();
    private final List<AgentEvent> events = new ArrayList<>();
    private final AgentContext state = OfflineBeans.context(TeachingScenario.planned(), events::add);
    private final ContextManager memory;

    AgentLoopDecisionTest() throws InterruptedException {
        String text = "推荐特色饭店";
        IntentProposal request = Json.read("{\"type\":\"RECOMMEND_FOOD\"}", IntentProposal.class);
        state.accept(new ExecutionRouter().route(new IntentValidator().validate(request, state, text), state));
        memory = OfflineBeans.contexts(ContextBudgetManager.defaults(), (sources, facts, hint, resources) -> fail())
                .create(state, text, "offline", null);
    }

    @Test void lastTurnIsReservedForDeliveryAndTheNextTurnIsIllegal() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail("已经没有规划轮次"));
        Decision result = loop.decide(state, memory, limits.getMaxTurns() - 1, 0, events::add);
        assertEquals(Stop.LIMIT, state.getResources().getImage().getStop());
        assertTrue(result.getReply().contains("已达本轮执行额度"));
        assertFalse(result.isRepair());
        assertNull(result.getAction());

        BizException error = assertThrows(BizException.class,
                () -> loop.decide(state, memory, limits.getMaxTurns(), 0, events::add));
        assertTrue(error.getMessage().contains(limits.getMaxTurns() + " 轮限制"));
        assertEquals(0, state.getResources().getImage().getRequests());
    }

    @Test void exhaustedToolBudgetStopsBeforeTheModelCall() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail("工具额度已用完"));
        Decision result = loop.decide(state, memory, 0, limits.getMaxCalls(), events::add);
        assertTrue(result.getReply().contains("已达本轮执行额度"));
        assertEquals(Stop.LIMIT, state.getResources().getImage().getStop());
        assertEquals(0, state.getResources().getImage().getRequests());
    }

    @Test void repairNeedsAnotherPlanningTurnAndNeverStreamsTheDraft() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> {
            emit.accept(AgentEvent.delta("未核验的草稿"));
            return AiMessage.from("未核验的草稿");
        });
        int lastPlanningTurn = limits.getMaxTurns() - 2;
        Decision result = loop.decide(state, memory, lastPlanningTurn, 0, events::add);
        assertFalse(result.isRepair());
        assertNull(state.getSearch().getFeedback());
        assertEquals(Stop.MISSING, state.getResources().getImage().getStop());
        assertTrue(result.getReply().contains("未完成要求"));
        assertTrue(events.stream().noneMatch(event -> event.getText().contains("未核验的草稿")));
    }

    @Test void repairFeedbackIsUsedByTheNextRequestThenCleared() throws Exception {
        int penultimatePlanningTurn = limits.getMaxTurns() - 3;
        AgentLoop first = OfflineBeans.loop((request, emit) -> AiMessage.from("还没有结果"));
        Decision retry = first.decide(state, memory, penultimatePlanningTurn, 0, events::add);
        assertTrue(retry.isRepair());
        assertNull(retry.getReply());
        assertNull(retry.getAction());
        String issue = state.getSearch().getFeedback();
        assertNotNull(issue);
        AgentLoop next = OfflineBeans.loop((request, emit) -> {
            assertTrue(request.messages().stream().filter(UserMessage.class::isInstance)
                    .map(UserMessage.class::cast).anyMatch(message -> message.singleText().contains(issue)));
            return lookup("next");
        });
        Decision decision = next.decide(state, memory, penultimatePlanningTurn + 1, 0, events::add);
        assertFalse(decision.isRepair());
        assertEquals(FIND_RESTAURANTS, decision.getAction().getCalls().get(0).getName());
        assertNull(state.getSearch().getFeedback());
        assertTrue(events.stream().noneMatch(event -> event.getType() == AgentEvent.Kind.DELTA));
    }

    @Test void stalledSearchTakesPrecedenceOverExhaustedBudget() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail("无进展时不再调用模型"));
        Set<String> ids = new HashSet<>();
        for (int i = 0; i <= limits.getStagnantBatches(); i++) {
            loop.execute(state, memory, ActionData.from(lookup("read-" + i)), ids);
        }
        Decision result = loop.decide(state, memory, limits.getMaxTurns() - 1, limits.getMaxCalls(), events::add);
        assertEquals(Stop.STAGNANT, state.getResources().getImage().getStop());
        assertTrue(result.getReply().contains("继续查询没有取得新进展"));
    }

    @Test void progressDistinguishesTheFirstPlanFromARevisionAndDelivery() throws Exception {
        ArrayDeque<AiMessage> replies = new ArrayDeque<>();
        replies.add(lookup("first"));
        replies.add(AiMessage.from("直接采用草稿"));
        AgentLoop loop = OfflineBeans.loop((request, emit) -> replies.remove());

        Decision first = loop.decide(state, memory, 0, 0, events::add);
        assertEquals(AgentEvent.progress("正在规划候选方案…"), events.get(0));
        Set<String> ids = new HashSet<>();
        loop.execute(state, memory, first.getAction(), ids);
        events.clear();
        Decision result = loop.decide(state, memory, 1, ids.size(), events::add);
        assertEquals(AgentEvent.progress("正在根据结果调整下一步…"), events.get(0));
        assertEquals(Stop.ANSWER, state.getResources().getImage().getStop());
        assertTrue(result.getReply().contains("龙井虾仁"));
        assertFalse(result.getReply().contains("直接采用草稿"));
    }

    @Test void lastAvailableCallIsAllowedButTheNextBatchDoesNotConsumeIds() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail());
        Set<String> ids = new HashSet<>();
        for (int n = 1; n < limits.getMaxCalls(); n++) ids.add("previous-" + n);
        loop.execute(state, memory, ActionData.from(lookup("last")), ids);
        assertTrue(ids.contains("last"));
        assertFalse(state.getRestaurants().isEmpty());

        BizException error = assertThrows(BizException.class,
                () -> loop.execute(state, memory, ActionData.from(lookup("extra")), ids));
        assertEquals(BizException.Kind.TURN_LIMIT, error.getKind());
        assertFalse(ids.contains("extra"));
        assertEquals(1, state.getResources().getImage().getToolCalls().get(FIND_RESTAURANTS));
    }

    @Test void malformedBatchIsRejectedBeforeReservingAnyCall() {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail());
        Set<String> ids = new HashSet<>();
        for (String invalid : Arrays.asList(null, " ", "fresh")) {
            ActionData batch = new ActionData(null, List.of(
                    new ActionData.Call("fresh", FIND_RESTAURANTS, "{}"),
                    new ActionData.Call(invalid, FIND_RESTAURANTS, "{}")));
            BizException error = assertThrows(BizException.class, () -> loop.execute(state, memory, batch, ids));
            assertEquals(BizException.Kind.PROTOCOL, error.getKind());
            assertTrue(ids.isEmpty());
            assertTrue(state.getResources().getImage().getToolCalls().isEmpty());
        }
    }

    @Test void readAndTrialInOneBatchCannotPartiallyUpdateThePlan() throws Exception {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail());
        ActionData batch = new ActionData(null, List.of(
                new ActionData.Call("read", FIND_RESTAURANTS, "{}"),
                new ActionData.Call("trial", EVALUATE_ITINERARY, "{}")));
        loop.execute(state, memory, batch, new HashSet<>());
        assertTrue(state.getRestaurants().isEmpty());
        assertTrue(state.getSearch().getTrials().isEmpty());
    }

    @Test void interruptionStopsTheTrialBeforeItChangesThePlan() {
        AgentLoop loop = OfflineBeans.loop((request, emit) -> fail());
        ActionData trial = new ActionData(null, List.of(new ActionData.Call("trial", EVALUATE_ITINERARY, "{}")));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> loop.execute(state, memory, trial, new HashSet<>()));
        } finally {
            Thread.interrupted();
        }
        assertTrue(state.getSearch().getTrials().isEmpty());
    }

    private static AiMessage lookup(String id) {
        return AiMessage.from(ToolExecutionRequest.builder().id(id).name(FIND_RESTAURANTS).arguments("{}").build());
    }
}
