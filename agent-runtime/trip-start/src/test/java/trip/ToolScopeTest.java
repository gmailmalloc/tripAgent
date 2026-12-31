package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import trip.application.agent.ContextBudgetManager;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.domain.hotel.HotelTier;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class ToolScopeTest {
    private AiMessage trial(String tier, String alternative) {
        Map<String, Object> fields = obj("hotel_tier", tier);
        if (alternative != null) fields.put("alternative", alternative);
        return AiMessage.from(ToolExecutionRequest.builder().id("trial").name("evaluate_itinerary")
                .arguments(json(fields)).build());
    }

    private AgentSnapshot comfort() throws Exception {
        AgentSnapshot economy = TeachingScenario.planned();
        AgentResult budget = TeachingScenario.play(economy, HangzhouRecording.turns().get(8));
        return TeachingScenario.play(budget.getSnapshot(), HangzhouRecording.turns().get(9)).getSnapshot();
    }

    private AgentResult run(String text, AiMessage... steps) throws Exception {
        Deque<AiMessage> replies = new ArrayDeque<>(Arrays.asList(steps));
        return OfflineBeans.chat((request, emit) -> replies.isEmpty() ? AiMessage.from("结束") : replies.remove(),
                OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults())
                .handle(comfort(), text, null, event -> {});
    }

    private AgentResult tryTicket(String allowed, String selected) throws Exception {
        HangzhouRecording.Turn turn = HangzhouRecording.turns().get(13);
        String clause = allowed == null ? "即使没票也不要换景点" : "没票只允许换" + allowed;
        String text = turn.getText().replace("没票就换景点，选文化馆", clause);
        Map<String, Object> intent = object(turn.getSteps().get(0).getText());
        if (allowed == null) {
            intent.remove("alternatives");
            list(intent.get("evidence")).removeIf(item -> "CHANGE_TICKET".equals(map(item).get("field")));
        } else {
            for (Object evidence : list(intent.get("evidence"))) {
                if ("CHANGE_TICKET".equals(map(evidence).get("field"))) map(evidence).put("source", clause);
            }
        }
        return run(text, AiMessage.from(json(intent)), turn.getSteps().get(1).answer(),
                trial("comfort", selected), turn.getSteps().get(3).answer());
    }

    @Test
    void samePermissionAndDifferentTargetsAreNotInterchangeable() throws Exception {
        AgentResult correct = tryTicket("文化馆", "文化馆");
        assertEquals("文化馆", correct.getSnapshot().getState().getTrip().getTicketName());
        assertTrue(correct.getSnapshot().getState().getTicket().isAvailable());
        AgentResult wrong = tryTicket("文化馆", "特展");
        assertEquals("热门特展", wrong.getSnapshot().getState().getTrip().getTicketName());
        assertFalse(wrong.getSnapshot().getState().getTicket().isAvailable());
        assertTrue(wrong.getReply().contains("未完成"));
    }

    @Test
    void noReplacementWithoutPermissionEvenWhenSoldOut() throws Exception {
        AgentResult result = tryTicket(null, "文化馆");
        assertEquals("热门特展", result.getSnapshot().getState().getTrip().getTicketName());
        assertFalse(result.getSnapshot().getState().getTicket().isAvailable());
        assertTrue(result.getSteps().stream().anyMatch(step -> step.getResult().contains("授权")));
    }

    @Test
    void conditionalDowngradeCannotSkipTheExistingFeasibleHotel() throws Exception {
        String condition = "只有超预算才允许换经济型";
        String proposal = json(obj("type", "OPTIMIZE_TRIP", "alternatives", array("HOTEL_TIER"),
                "evidence", array(obj("field", "CHANGE_HOTEL", "effect", "ALLOW", "source", condition))));
        AgentResult result = run(condition, AiMessage.from(proposal), HangzhouRecording.turns().get(13)
                .getSteps().get(1).answer(), trial("economy", null));
        assertEquals(HotelTier.COMFORT, result.getSnapshot().getState().getPlan().getHotelTier());
        assertEquals(920, result.getSnapshot().getState().getPlan().getTotalCny());
    }

    @Test
    void conditionalPermissionCannotBeRelabeledAsDirectModification() throws Exception {
        String condition = "只有超预算才允许换经济型";
        String raw = json(obj("type", "MODIFY_TRIP", "hotel_tier", "economy",
                "evidence", array(obj("field", "HOTEL_TIER", "value", "economy",
                        "effect", "ALLOW", "source", condition))));
        AgentResult result = run(condition, AiMessage.from(raw), AiMessage.from(raw));
        assertEquals(920, result.getSnapshot().getState().getPlan().getTotalCny());
    }
}
