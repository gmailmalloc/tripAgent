package trip;

import org.junit.jupiter.api.Test;
import trip.application.agent.ExecutionBudget.Image;
import trip.application.agent.ExecutionBudget.Stop;
import trip.application.agent.ExecutionBudget;
import trip.application.agent.ExecutionBudgetFactory;
import trip.application.agent.RunLimits;
import trip.client.json.Json;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.client.api.ToolContract.CHECK_TICKETS;
import static trip.client.api.ToolContract.SEARCH_HOTELS;

class ExecutionBudgetTest {
    @Test
    void telemetrySeparatesTurnsWithinOneSessionAndKeepsTheIdAcrossResume() {
        String first = "same-session:0:first-run";
        String second = "same-session:1:second-run";
        ExecutionBudgetFactory factory = OfflineBeans.budgets(RunLimits.defaults());
        ExecutionBudget budget = factory.create(null, first);
        assertNotEquals(budget.getTurnId(), factory.create(null, second).getTurnId());
        assertEquals(budget.getTurnId(), factory.create(budget.getImage(), first).getTurnId());
        assertFalse(budget.getTurnId().contains("session"));
    }

    @Test void checksAllToolAllowancesBeforeSubmittingTheBatch() {
        ExecutionBudget budget = OfflineBeans.budget(RunLimits.defaults(), null);
        budget.reserveTools(List.of(CHECK_TICKETS, CHECK_TICKETS));
        assertThrows(BizException.class,
                () -> budget.reserveTools(List.of(SEARCH_HOTELS, CHECK_TICKETS, CHECK_TICKETS)));
        assertEquals(Map.of(CHECK_TICKETS, 2), budget.getImage().getToolCalls());
        budget.reserveTools(List.of(CHECK_TICKETS));
        assertEquals(3, budget.getImage().getToolCalls().get(CHECK_TICKETS));
    }

    @Test void oldCheckpointRestoresLimitsWithoutCarryingObsoleteStatistics() {
        String legacy = "{\"elapsed_millis\":1000,\"requests\":2,\"input_tokens\":111,\"output_tokens\":23,"
                + "\"estimated\":1,\"tool_calls\":{\"check_tickets\":2},"
                + "\"cache_hits\":1,\"rejections\":0,\"stop\":\"FAILURE\"}";
        Image saved = Json.read(legacy, Image.class);
        ExecutionBudget restored = OfflineBeans.budget(RunLimits.defaults(), saved);
        restored.reserveTools(List.of(CHECK_TICKETS));
        Image current = restored.getImage();
        assertTrue(current.getElapsedMillis() >= 1000);
        assertEquals(2, current.getRequests());
        assertEquals(111, current.getInputTokens());
        assertEquals(23, current.getOutputTokens());
        assertEquals(Stop.FAILURE, current.getStop());
        assertEquals(Map.of(CHECK_TICKETS, 3), current.getToolCalls());
        assertEquals(Map.of(CHECK_TICKETS, 2), saved.getToolCalls());
        assertThrows(BizException.class, () -> restored.reserveTools(List.of(CHECK_TICKETS)));
        assertEquals(current, Json.read(Json.stringify(current), Image.class));
        assertEquals(java.util.Set.of("elapsed_millis", "requests", "input_tokens", "output_tokens", "tool_calls", "stop"),
                Wire.fields(current).keySet());
    }

    @Test void elapsedTimeAndGlobalToolLimitSurviveRestart() {
        int maxCalls = OfflineBeans.settings().getLoop().getMaxCalls();
        Image used = new Image(1000, 0, 0, 0, Map.of("other", maxCalls), null);
        ExecutionBudget restored = OfflineBeans.budget(RunLimits.defaults(), used);
        BizException limit = assertThrows(BizException.class, () -> restored.reserveTools(List.of(SEARCH_HOTELS)));
        assertEquals(BizException.Kind.TURN_LIMIT, limit.getKind());
        assertEquals(used.getToolCalls(), restored.getImage().getToolCalls());

        RunLimits oneSecond = new RunLimits(Duration.ofSeconds(1), 1000, 2, Map.of());
        ExecutionBudget expired = OfflineBeans.budget(oneSecond, used);
        assertEquals(BizException.Kind.TURN_LIMIT,
                assertThrows(BizException.class, expired::getRemainingMillis).getKind());
    }
}
