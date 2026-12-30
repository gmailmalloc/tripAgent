package trip.application.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.Test;
import trip.OfflineBeans;
import trip.TeachingScenario;
import trip.application.agent.AgentContext;
import trip.client.json.Json;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ToolCallGuardTest {
    @Test void cacheRestoresTypedDataAndDeduplicates() {
        AgentContext state=OfflineBeans.context(TeachingScenario.planned(),e->{});
        ToolExecutor executor=OfflineBeans.tools(state,OfflineBeans.travel(OfflineBeans.policy()::check));
        ToolExecutionRequest query=ToolExecutionRequest.builder().id("h").name("search_hotels").arguments("{}").build();
        String first=executor.execute(query).text();
        ToolCallGuard.Image saved=Json.read(Json.stringify(state.getGuard().getImage()),ToolCallGuard.Image.class);
        AgentContext next=OfflineBeans.context(TeachingScenario.planned(),e->{});
        next.getGuard().restore(saved);
        ToolExecutor second=OfflineBeans.tools(next,OfflineBeans.travel(OfflineBeans.policy()::check));
        assertEquals(first,second.execute(query).text());
        assertTrue(next.getTracker().isCacheHit());
    }
    @Test void mismatchedOrUnknownKeysAreRejected() {
        ToolCallGuard guard=new ToolCallGuard();
        ToolCallGuard.Key key=new ToolCallGuard.Key("check_tickets","{}");
        assertThrows(IllegalArgumentException.class,()->guard.remember(key,
                new ToolResult.Hotels(new TripTools.HotelOptions(List.of()))));
        ToolCallGuard.Read invalid=new ToolCallGuard.Read(new ToolCallGuard.Key("unknown","{}"),"{}");
        assertThrows(IllegalStateException.class,()->guard.restore(new ToolCallGuard.Image(List.of(invalid))));
        assertTrue(guard.getImage().getReads().isEmpty());
    }
}
