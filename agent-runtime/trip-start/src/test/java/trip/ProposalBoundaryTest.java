package trip;

import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.application.agent.ContextBudgetManager;
import trip.application.intent.IntentProposal;
import trip.application.intent.IntentValidator;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.client.json.Json;
import trip.domain.booking.*;
import trip.domain.memory.*;
import trip.infrastructure.persistence.SessionStore;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class ProposalBoundaryTest {
    @TempDir
    Path dir;

    private AgentSnapshot initial() {
        return TeachingScenario.planned();
    }

    /**
     * 在模型重复提交同一份错误提案时，检查最终结果与历史消息标记。
     */
    private AgentResult submit(AgentSnapshot initial, String text, String proposal) throws Exception {
        return OfflineBeans.chat((request, emit) -> AiMessage.from(proposal),
                OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults())
                .handle(initial, text, null, event -> {});
    }

    private String budget(String source, int amount) {
        return json(obj("type", "MODIFY_TRIP", "changes", obj("budget", amount),
                "evidence", array(obj("field", "BUDGET", "effect", "ALLOW",
                        "source", source, "value", String.valueOf(amount)))));
    }

    private String quote(String source) {
        return json(obj("type", "PREVIEW_QUOTE", "evidence",
                array(obj("field", "QUOTE", "effect", "ALLOW", "source", source))));
    }

    @Test
    void fullNegativeClauseIsNotPermission() throws Exception {
        String text = "不要把房票预算改成1000元";
        AgentResult result = submit(initial(), text, budget(text, 1000));
        assertEquals(800, result.getSnapshot().getState().getTrip().getBudget());
        assertEquals("CLARIFY", result.getSteps().get(0).getResult());
    }

    @Test
    void identicalModelValuesCannotOverrideUserAmount() throws Exception {
        String text = "房票预算改成1000元";
        assertEquals(800, submit(initial(), text, budget(text, 5000)).getSnapshot().getState().getTrip().getBudget());
        assertEquals(1000, submit(initial(), text, budget(text, 1000)).getSnapshot().getState().getTrip().getBudget());
        String unrelated = "这趟改成3人";
        assertEquals(800, submit(initial(), unrelated, budget(unrelated, 3)).getSnapshot().getState().getTrip().getBudget());
    }

    @Test
    void quoteMustBeAnAffirmativeRequest() throws Exception {
        for (String text : Arrays.asList("不要申请模拟报价。", "如果申请报价会怎样？", "确认", "只查预算")) {
            AgentResult result = submit(initial(), text, quote(text));
            assertNull(result.getSnapshot().getPending(), text);
            assertNull(result.getSnapshot().getState().getOrder());
        }
        assertNotNull(submit(initial(), "请按当前方案申请模拟报价", quote("请按当前方案申请模拟报价"))
                .getSnapshot().getPending());
    }

    private String preference(String source, String subject, String value) {
        return json(obj("type", "UPDATE_PREFERENCE", "memory_operations",
                array(obj("op", "ADD", "subject", subject, "key", "口味", "value", value, "evidence", source))));
    }

    @Test
    void firstPersonReferenceMustBeProvedByTheOriginalDeclaration() throws Exception {
        String self = "我喜欢茶文化。";
        String other = "妈妈喜欢茶文化。";
        for (String text : Arrays.asList(self, other)) {
            String proposal = json(obj("type", "UPDATE_PREFERENCE", "memory_operations",
                    array(obj("op", "ADD", "subject", "用户", "key", "兴趣", "value", "茶文化", "evidence", text))));
            MemorySnapshot facts = submit(initial(), text, proposal).getSnapshot().getState().getSummary().getMemory();
            if (self.equals(text)) {
                assertEquals(1, facts.getFacts().size());
                assertEquals("我", facts.getFacts().get(0).getSubject());
            } else {
                assertTrue(facts.getFacts().isEmpty());
            }
        }
    }

    @Test
    void doNotRememberNegatedOrTemporaryFoodChoices() throws Exception {
        for (String text : Arrays.asList("我不喜欢素食。", "只在这顿吃素食，不要记录。", "我喜欢素食，但不要记住。")) {
            AgentResult result = submit(initial(), text, preference(text, "我", "素食"));
            AgentSnapshot.State state = result.getSnapshot().getState();
            assertTrue(state.getSummary().getMemory().getFacts().isEmpty(), text);
            assertTrue(state.getMessages().get(0).isSkipMemory(), text);
        }
    }

    @Test
    void historicalExtractionCannotTurnATemporaryChoiceIntoAPreference() {
        String text = "只在这顿吃清淡，不要记录。";
        MemoryOperation op = new MemoryOperation(MemoryOperation.Action.ADD, "我", "口味", "清淡",
                null, null, "吃清淡", 1);
        MemorySnapshot facts = initial().getState().getSummary().consolidatePreferences(
                new MemoryPatch(Collections.singletonList(op)), Collections.singletonMap(1, text));
        assertTrue(facts.getFacts().isEmpty());
    }

    @Test
    void hotelEvidenceCanIncludeAnUnchangedSchedule() throws Exception {
        AgentSnapshot before = TeachingScenario.play(initial(), HangzhouRecording.turns().get(8)).getSnapshot();
        String input = "现在换成舒适型酒店，日程不变。";
        for (String value : Arrays.asList("舒适型", "comfort")) {
            AgentSnapshot.State state = submit(before, input, hotel(input, value)).getSnapshot().getState();
            assertEquals(920, state.getPlan().getTotalCny());
            assertEquals(before.getState().getTrip().getSchedule(), state.getTrip().getSchedule());
        }
    }

    private String hotel(String source, String value) {
        return json(obj("type", "MODIFY_TRIP", "hotel_tier", "comfort", "evidence",
                array(obj("field", "HOTEL_TIER", "effect", "ALLOW", "source", source, "value", value))));
    }

    @Test
    void aHotelClauseCannotDropAConditionOrOverrideAConflict() throws Exception {
        String clause = "换成舒适型酒店";
        for (String user : Arrays.asList("如果超预算，" + clause, clause + "？", clause + "，改住经济型酒店",
                "不要" + clause)) {
            AgentSnapshot before = initial();
            assertEquals(before.getState().getPlan(), submit(before, user, hotel(clause, "comfort"))
                    .getSnapshot().getState().getPlan(), user);
        }
    }

    @Test
    void standaloneTasteChangeIsReconsideredBeforeOpeningRestaurantTools() throws Exception {
        AgentSnapshot family = withFamily();
        String text = "妈妈现在想吃素食。";
        MemoryFact prior = family.getState().getSummary().getMemory().getFacts().get(0);
        String suggestion = json(obj("type", "RECOMMEND_FOOD", "dining_preference", "素食"));
        String update = json(obj("type", "UPDATE_PREFERENCE", "memory_operations", array(obj("op", "UPDATE",
                "target_id", prior.getId(), "expected_version", prior.getVersion(), "value", "素食", "evidence", text))));
        AgentResult result = AgentTest.replay(family, text, AiMessage.from(suggestion), AiMessage.from(update));
        assertEquals("WORKFLOW/PREFERENCE", result.getSteps().get(0).getResult());
        assertEquals("素食", result.getSnapshot().getState().getSummary().getMemory().getFacts().get(0).getValue());
        assertTrue(result.getSnapshot().getState().getRestaurants().isEmpty());
    }

    @Test
    void explicitFoodRequestCanAccompanyAPreference() throws Exception {
        AgentSnapshot family = withFamily();
        String request = "妈妈现在想吃素食，请推荐饭店。";
        List<HangzhouRecording.Step> food = HangzhouRecording.turns().get(4).getSteps();
        AgentResult result = AgentTest.replay(family, request, AiMessage.from(json(obj("type", "RECOMMEND_FOOD",
                "dining_preference", "素食"))), food.get(1).answer(), food.get(2).answer());
        assertEquals("AGENT", result.getSteps().get(0).getResult());
        assertFalse(result.getSnapshot().getState().getRestaurants().isEmpty());
        assertEquals(family.getState().getSummary().getMemory(), result.getSnapshot().getState().getSummary().getMemory());
    }

    private AgentSnapshot withFamily() throws Exception {
        String mother = "妈妈喜欢清淡口味。";
        String me = "我喜欢素食。";
        AgentSnapshot first = submit(initial(), mother, preference(mother, "妈妈", "清淡")).getSnapshot();
        AgentSnapshot second = submit(first, me, preference(me, "我", "素食")).getSnapshot();
        assertEquals(2, second.getState().getSummary().getMemory().getFacts().size());
        return second;
    }

    @Test
    void correctVersionButWrongPersonCannotBeDeleted() throws Exception {
        AgentSnapshot family = withFamily();
        MemorySnapshot old = family.getState().getSummary().getMemory();
        String text = "忘掉妈妈的口味偏好。";
        for (MemoryFact fact : old.getFacts()) {
            String proposal = json(obj("type", "UPDATE_PREFERENCE", "memory_operations",
                    array(obj("op", "DELETE", "target_id", fact.getId(),
                            "expected_version", fact.getVersion(), "evidence", text))));
            MemorySnapshot result = submit(family, text, proposal).getSnapshot().getState().getSummary().getMemory();
            if ("我".equals(fact.getSubject())) assertEquals(old, result);
            else assertFalse(result.getFacts().get(0).isActive());
        }
    }

    @Test
    void namedDinerWinsOverMoreRecentFacts() throws Exception {
        AgentSnapshot family = withFamily();
        List<HangzhouRecording.Step> food = HangzhouRecording.turns().get(4).getSteps();
        AgentResult result = AgentTest.replay(family, "按妈妈的偏好推荐杭州特色饭店。",
                AiMessage.from(json(obj("type", "RECOMMEND_FOOD"))), food.get(1).answer(), food.get(2).answer());
        assertEquals("清淡", result.getSnapshot().getState().getRestaurants().get(0).getFlavor());
    }

    @Test
    void ambiguousDinersAndContradictoryModelValuesNeedClarification() throws Exception {
        AgentSnapshot family = withFamily();
        IntentValidator validator = new IntentValidator();
        for (String text : Arrays.asList("按妈妈的偏好推荐饭店", "按偏好推荐饭店")) {
            IntentProposal proposal = Json.read(json(obj("type", "RECOMMEND_FOOD",
                    "dining_preference", "素食")), IntentProposal.class);
            assertThrows(BizException.class, () -> validator.validate(proposal, OfflineBeans.context(family, e -> {}), text));
        }
    }

    @Test
    void unrelatedPreferenceKeyDoesNotSelectFood() {
        MemoryFact food = new MemoryFact("m", 1, "我", "口味", "素食", "我吃素食", 1, true);
        MemoryFact color = new MemoryFact("c", 1, "我", "配色", "清淡", "配色清淡", 3, true);
        MemorySnapshot memory = new MemorySnapshot(2, Arrays.asList(food, color));
        assertEquals("素食", memory.latestMatchingValue(OfflineBeans.policy().getDiningOptions()));
    }

    @Test
    void reconstructedOrderCannotActAsANewDecision() throws Exception {
        SessionStore store = OfflineBeans.store(dir.resolve("approval.db"));
        BookingQuote q = TeachingScenario.quote(initial());
        for (long expiry : new long[]{1, q.getExpiresAt()}) {
            BookingQuote frozen = new BookingQuote("q" + expiry, expiry, q.getTripId(), q.getVersion(),
                    q.getDestination(), q.getCheckIn(), q.getNights(), q.getQty(), q.getHotel(), q.getProduct(),
                    q.getDate(), q.getHotelCny(), q.getTicketCny(), q.getTotalCny());
            Booking restored = Booking.restore(frozen,
                    new BookingOrder(frozen.getQuoteId(), OrderStatus.CONFIRMED, frozen.getTotalCny()));
            String id = store.create().getId();
            store.transactional((sessions, trips, bookings) -> {
                bookings.save(id, Booking.restore(frozen, null), -1);
                return null;
            });
            assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
                bookings.save(id, restored, 0);
                return null;
            }));
            Booking saved = store.transactional((sessions, trips, bookings) -> bookings.find(frozen.getQuoteId()));
            assertNull(saved.getOrder());
            assertNotNull(restored.getOrder());
        }
    }

    @Test
    void unresolvedUserConsentIsNotRetriedAsAModelFormattingError() throws Exception {
        String text = "不要把房票预算改成1000元";
        AgentResult result = AgentTest.replay(initial(), text, AiMessage.from(budget(text, 1000)));
        assertEquals("CLARIFY", result.getSteps().get(0).getResult());
        assertEquals(800, result.getSnapshot().getState().getTrip().getBudget());
    }

    @Test
    void meaningfulPreferenceClauseMayAccompanyAnotherRequest() throws Exception {
        String clause = "我喜欢清淡口味";
        AgentResult saved = submit(initial(), clause + "，推荐当地饭店。", preference(clause, "我", "清淡"));
        assertEquals("清淡", saved.getSnapshot().getState().getSummary().getMemory().getFacts().get(0).getValue());
    }

    @Test
    void anUnrelatedNumberCannotAuthorizePeopleOrDays() throws Exception {
        String source = "出行人数改为3人";
        String wrong = json(obj("type", "MODIFY_TRIP", "changes", obj("qty", 8),
                "evidence", array(obj("field", "QTY", "effect", "ALLOW", "source", source, "value", "8"))));
        assertEquals(2, submit(initial(), source, wrong).getSnapshot().getState().getTrip().getQty());
    }

    @Test
    void literalQuantityInANegatedInstructionIsNotAuthorization() throws Exception {
        String source = "不要改成3人";
        String raw = json(obj("type", "MODIFY_TRIP", "changes", obj("qty", 3),
                "evidence", array(obj("field", "QTY", "effect", "ALLOW", "source", source, "value", "3"))));
        assertEquals(2, submit(initial(), source, raw).getSnapshot().getState().getTrip().getQty());
    }
}
