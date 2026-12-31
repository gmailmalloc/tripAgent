package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.junit.jupiter.api.Test;
import trip.application.executor.ChatCmdExe;
import trip.application.graph.GraphRun;
import trip.client.json.Json;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TravelPolicy;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Trip;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

/**
 * 固定用户要求和原行程，仅改变模型的表达或供给事实。断言业务结果，不限定模型调用顺序。
 */
class RouteInvariantTest {
    private final AtomicInteger ids = new AtomicInteger();

    private AgentResult play(TravelPolicy policy, String text, AiMessage... outputs) throws Exception {
        Trip trip = TeachingScenario.planned().getState().restoreTrip();
        Trip before = trip.recordAvailability(policy.check(TicketQuery.from(trip)));
        AgentSnapshot snapshot = new AgentSnapshot(AgentSnapshot.State.from(before, null, Collections.emptyList(), null), null);
        Deque<AiMessage> answers = new ArrayDeque<>(Arrays.asList(outputs));
        return OfflineBeans.chatWithPolicy((request, emit) -> answers.isEmpty()
                ? AiMessage.from("结束") : answers.remove(), policy).handle(snapshot, text, null, event -> {});
    }

    private AiMessage action(String name, Object... fields) {
        return AiMessage.from(ToolExecutionRequest.builder().id("test-" + ids.incrementAndGet())
                .name(name).arguments(json(obj(fields))).build());
    }

    private Map<String, Object> allow(String field, String source, String value) {
        return obj("field", field, "effect", "ALLOW", "source", source, "value", value);
    }

    private AiMessage direct(String key, Object value, String evidenceField, String source) {
        return AiMessage.from(json(obj("type", "MODIFY_TRIP", "changes", obj(key, value),
                "evidence", array(allow(evidenceField, source, value.toString())))));
    }

    private TravelPolicy inventory(int remaining) {
        TravelPolicy base = OfflineBeans.policy();
        return new TravelPolicy(base.getHotels(), base.getTicketUnitCny(), base.getCapacity(),
                Collections.singletonMap("特展", remaining), base.getQuoteSeconds(), base.getDiningOptions());
    }

    private AgentSnapshot.State tryChange(int remaining, boolean workflow, String text) throws Exception {
        AiMessage proposal = workflow ? direct("ticket_name", "文化馆", "TICKET_NAME", text)
                : AiMessage.from(json(obj("type", "OPTIMIZE_TRIP", "alternatives", array("TICKET"),
                        "evidence", array(allow("CHANGE_TICKET", text, null)))));
        return play(inventory(remaining), text, proposal, action("search_attractions"), action("search_hotels"),
                action("check_tickets"), action("evaluate_itinerary", "hotel_tier", "economy", "alternative", "文化馆"),
                action("check_tickets")).getSnapshot().getState();
    }

    /**
     * 首次抽取使用较小额度，截断后仍允许在全局上限内重新提取完整证据。
     */
    @Test
    void truncatedIntentCanRecoverWithTheLargerContextLimit() throws Exception {
        List<Integer> limits = new ArrayList<>();
        String text = "改成三人";
        AgentResult result = OfflineBeans.chatWithIntentLimit((request, emit) -> {
            limits.add(request.maxOutputTokens());
            if (limits.size() == 1)
                throw new BizException(502, "输出达到限制", BizException.Kind.OUTPUT_LIMIT);
            return direct("qty", 3, "QTY", text);
        }, 2048).handle(TeachingScenario.planned(), text, null, event -> {});
        assertEquals(2, limits.size());
        assertEquals(2048, limits.get(0).intValue());
        assertTrue(limits.get(0) < limits.get(1));
        assertEquals(3, result.getSnapshot().getState().getTrip().getQty());
    }

    @Test
    void availableTicketCannotBeChangedThroughEitherRoute() throws Exception {
        for (String text : Arrays.asList("没票就换文化馆", "只有没票才换文化馆")) {
            for (boolean workflow : new boolean[]{false, true}) {
                AgentSnapshot.State result = tryChange(10, workflow, text);
                assertEquals("特展", result.getTrip().getTicketName(), text);
                assertTrue(result.getTicket().isAvailable());
                assertEquals(640, result.getPlan().getTotalCny());
            }
        }
    }

    @Test
    void soldOutFallbackRequiresFreshTicketOnBothRoutes() throws Exception {
        for (String text : Arrays.asList("没票就换文化馆", "只有没票才换文化馆")) {
            for (boolean workflow : new boolean[]{false, true}) {
                AgentSnapshot.State result = tryChange(0, workflow, text);
                assertEquals("文化馆", result.getTrip().getTicketName());
                assertNotNull(result.getTicket());
                assertTrue(result.getTicket().matches(result.getTrip()));
                assertTrue(result.getTicket().isAvailable());
                assertEquals(640, result.getPlan().getTotalCny());
            }
        }
    }

    /**
     * 重新加载已完成的条件换票，既要复用合法结果，也要发现原票重新可售。
     */
    @Test
    void completedReplacementRetainsItsProofAcrossResume() throws Exception {
        String text = "没票就换文化馆";
        AgentSnapshot before = TeachingScenario.planned();
        Deque<AiMessage> answers = new ArrayDeque<>(Arrays.asList(direct("ticket_name", "文化馆", "TICKET_NAME", text),
                action("search_attractions"), action("search_hotels"), action("check_tickets"),
                action("evaluate_itinerary", "hotel_tier", "economy", "alternative", "文化馆"),
                action("check_tickets"), AiMessage.from("结束")));
        AtomicReference<Checkpoint> saved = new AtomicReference<>();
        GraphRun run = GraphRun.transientRun().observing((node, state) -> {
            if ("finish".equals(node)) saved.set(new Checkpoint("saved",
                    Collections.<String, Object>singletonMap("frame", Json.stringify(state.getFrame())), node, "__END__"));
        });
        ChatCmdExe planner = OfflineBeans.chatWithPolicy((request, emit) -> answers.remove(), inventory(0));
        AgentResult original = planner.handleRun(run, before, text, event -> {});
        assertEquals("文化馆", original.getSnapshot().getState().getTrip().getTicketName());
        assertNotNull(saved.get());
        GraphRun resumed = new GraphRun(run.getSessionId(), run.getVersion(), run.getId(),
                saved.get(), run.getSaver(), run.getObserver());
        assertEquals(original, planner.handleRun(resumed, before, text, event -> {}));
        ChatCmdExe changed = OfflineBeans.chatWithPolicy((request, emit) -> fail("恢复时不得重放模型"), inventory(10));
        BizException error = assertThrows(BizException.class, () -> changed.handleRun(resumed, before, text, event -> {}));
        assertEquals(409, error.getStatus());
    }

    @Test
    void unconditionalTicketChangeStillWorks() throws Exception {
        String input = "第2天改看文化馆";
        AgentSnapshot.State after = play(inventory(10), input, direct("ticket_name", "文化馆", "TICKET_NAME", input))
                .getSnapshot().getState();
        assertEquals("文化馆", after.getTrip().getTicketName());
        assertNull(after.getTicket());
    }

    @Test
    void previousTurnSoldOutIsNotProofForThisTurn() throws Exception {
        String text = "没票就换文化馆";
        AgentSnapshot.State result = play(inventory(0), text, direct("ticket_name", "文化馆", "TICKET_NAME", text),
                action("search_attractions"), action("search_hotels"),
                action("evaluate_itinerary", "hotel_tier", "economy", "alternative", "文化馆"))
                .getSnapshot().getState();
        assertEquals("特展", result.getTrip().getTicketName());
    }

    @Test
    void aQuestionOrAnAmbiguousTargetCannotBeATicketInstruction() throws Exception {
        for (String text : Arrays.asList("没票就换文化馆？", "没票就换文化馆，没票就换特展")) {
            String source = text.replace("？", "");
            AgentSnapshot.State result = play(inventory(10), text, direct("ticket_name", "文化馆", "TICKET_NAME", source))
                    .getSnapshot().getState();
            assertEquals("特展", result.getTrip().getTicketName());
        }
    }

    /**
     * 固定同一供给和工具序列，只改变模型声明的目标。封闭任务可在拿到新票后直接交付，
     * 开放任务即使已有可行结果，也由模型判断是否继续。
     */
    @Test
    void finishOnlyAfterTheSelectedGoalAndFreshTicketAreVerified() throws Exception {
        for (String goal : Arrays.asList("VERIFY_SELECTION", "EXPLORE")) {
            String text = "没票就换文化馆";
            AiMessage intent = AiMessage.from(json(obj("type", "OPTIMIZE_TRIP", "completion", goal,
                    "alternatives", array("TICKET"), "evidence", array(allow("CHANGE_TICKET", text, null)))));
            AiMessage reads = AiMessage.from(Arrays.asList(
                    action("search_attractions").toolExecutionRequests().get(0),
                    action("search_hotels").toolExecutionRequests().get(0),
                    action("check_tickets").toolExecutionRequests().get(0)));
            Deque<AiMessage> script = new ArrayDeque<>(Arrays.asList(intent, reads,
                    action("evaluate_itinerary", "hotel_tier", "economy", "alternative", "文化馆"),
                    action("check_tickets")));
            if ("EXPLORE".equals(goal)) script.add(AiMessage.from("DONE"));
            AgentResult result = OfflineBeans.chatWithPolicy((request, emit) -> script.remove(), inventory(0))
                    .handle(TeachingScenario.planned(), text, null, ignored -> {});
            AgentSnapshot.State saved = result.getSnapshot().getState();
            assertTrue(script.isEmpty(), goal);
            assertEquals("文化馆", saved.getTrip().getTicketName());
            assertTrue(saved.getTicket().matches(saved.getTrip()) && saved.getTicket().isAvailable());
            assertTrue(result.getReply().contains("640"));
            assertFalse(result.getReply().contains("DONE"));
        }
    }

    @Test
    void closedGoalCannotSkipTheFreshTicketCheck() throws Exception {
        String text = "没票就换文化馆";
        AiMessage intent = AiMessage.from(json(obj("type", "OPTIMIZE_TRIP", "completion", "VERIFY_SELECTION",
                "alternatives", array("TICKET"), "evidence", array(allow("CHANGE_TICKET", text, null)))));
        AgentResult result = play(inventory(0), text, intent, action("check_tickets"),
                action("search_attractions"), action("search_hotels"),
                action("evaluate_itinerary", "hotel_tier", "economy", "alternative", "文化馆"),
                AiMessage.from("DONE"), AiMessage.from("DONE"));
        assertNull(result.getSnapshot().getState().getTicket());
        assertTrue(result.getReply().contains("未完成要求"));
    }

    private AgentResult quantity(String text, String source, int proposed) throws Exception {
        return play(OfflineBeans.policy(), text, direct("qty", proposed, "QTY", source));
    }

    @Test
    void equivalentNumbersGiveEquivalentDecisions() throws Exception {
        for (String text : Arrays.asList("改成3人", "改成三人", "改成３人", "改成三位")) {
            assertEquals(3, quantity(text, text, 3).getSnapshot().getState().getTrip().getQty(), text);
            AgentResult wrong = quantity(text, text, 8);
            assertEquals(2, wrong.getSnapshot().getState().getTrip().getQty(), text);
            assertEquals("CLARIFY", wrong.getSteps().get(0).getResult());
        }
    }

    @Test
    void unrelatedClauseCannotApproveAQuantity() throws Exception {
        AgentResult result = quantity("预算不变", "预算不变", 8);
        assertEquals(2, result.getSnapshot().getState().getTrip().getQty());
        assertEquals("CLARIFY", result.getSteps().get(0).getResult());
    }

    @Test
    void quotedClauseCannotDropQuestionMark() throws Exception {
        AgentResult result = quantity("改成3人？", "改成3人", 3);
        assertEquals(2, result.getSnapshot().getState().getTrip().getQty());
        assertEquals("CLARIFY", result.getSteps().get(0).getResult());
    }

    @Test
    void aMentionOfThreeDoesNotAlwaysChangeThePartySize() throws Exception {
        for (String text : Arrays.asList("改成三人吗", "如果改成三人", "想住3人间", "改成3人，还是4人")) {
            AgentResult result = quantity(text, text, 3);
            assertEquals(2, result.getSnapshot().getState().getTrip().getQty(), text);
            assertEquals("CLARIFY", result.getSteps().get(0).getResult());
        }
    }

    @Test
    void aVisitDayCannotGrantDurationAndViceVersa() throws Exception {
        for (String text : Arrays.asList("第四天看展", "第４天看展")) {
            AgentResult result = play(OfflineBeans.policy(), text, direct("days", 4, "DAYS", text));
            assertEquals(3, result.getSnapshot().getState().getTrip().getDays());
            assertEquals("CLARIFY", result.getSteps().get(0).getResult());
        }
    }

    private AgentSnapshot.State food(String text, String proposed) throws Exception {
        return play(OfflineBeans.policy(), text, AiMessage.from(json(obj("type", "RECOMMEND_FOOD",
                "dining_preference", proposed))), action("find_restaurants")).getSnapshot().getState();
    }

    @Test
    void excludedFlavorsNeverBecomePreferredEvenIfModelSelectsThem() throws Exception {
        for (String hint : Arrays.asList(null, "素食")) {
            for (String text : Arrays.asList("不要推荐素食餐厅", "有没有不做素食的餐厅", "今天不吃素食")) {
                AgentSnapshot.State state = food(text, hint);
                assertFalse(state.getRestaurants().isEmpty());
                assertTrue(state.getRestaurants().stream().noneMatch(r -> "素食".equals(r.getFlavor())), text);
                assertEquals(640, state.getPlan().getTotalCny());
                assertTrue(state.getSummary().getMemory().getFacts().isEmpty());
            }
        }
    }

    @Test
    void requiredFlavorMustFilterTheGeneralListWhileSoftPreferenceCanFallBack() throws Exception {
        List<Restaurant> strict = food("我只吃清淡口味，推荐饭店", "清淡").getRestaurants();
        assertFalse(strict.isEmpty());
        assertTrue(strict.stream().allMatch(r -> "清淡".equals(r.getFlavor())));
        assertTrue(food("我喜欢清淡口味，推荐饭店", "清淡").getRestaurants().size() > strict.size());
        List<Restaurant> vegetarian = food("推荐素食餐厅", null).getRestaurants();
        assertFalse(vegetarian.isEmpty());
        assertTrue(vegetarian.stream().allMatch(r -> "素食".equals(r.getFlavor())));
    }
}
