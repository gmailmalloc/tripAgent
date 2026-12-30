package trip;

import org.junit.jupiter.api.Test;
import trip.application.agent.ExecutionBudget;
import trip.application.graph.ActionData;
import trip.application.graph.GraphRun;
import trip.application.intent.IntentProposal;
import trip.application.tool.TripTools;
import trip.client.dto.SessionRequest;
import trip.client.dto.StreamEvent;
import trip.client.json.Json;
import trip.client.json.WebJson;
import trip.domain.trip.TripChanges;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class JsonBoundaryTest {
    @Test
    void legacyWebFieldsAreIgnoredButToolArgumentsRemainStrict() throws IOException {
        String raw = "{\"version\":3,\"quote_id\":\"q\",\"approved\":false,\"total_cny\":1}";
        SessionRequest request = WebJson.readRequest(raw.getBytes(UTF_8));
        assertEquals(3, request.requiredVersion());
        assertEquals(Boolean.FALSE, request.getApproved());
        assertEquals("q", request.getQuoteId());
        assertFalse(fields(request).containsKey("total_cny"));
        assertThrows(BizException.class, () -> Json.read("{\"day\":1}", TripTools.EvaluateItineraryRequest.class));
        assertThrows(BizException.class, () -> Json.read("{\"day\":1,\"extra\":2}", TripTools.EvaluateItineraryRequest.class));
    }

    @Test
    void streamAndToolResponsesPreserveOmissionRules() throws IOException {
        assertEquals("data: {\"type\":\"clear\"}\n\n", new String(WebJson.event(new StreamEvent("clear", null)), UTF_8));
        TripTools.HotelOptions hotels = new TripTools.HotelOptions(Collections.emptyList());
        assertEquals(obj("hotels", array()), fields(hotels));
        TripTools.RestaurantOptions food = new TripTools.RestaurantOptions(Collections.emptyList());
        assertEquals(obj("candidates", array()), fields(food));
    }

    @Test
    void computedPropertiesCannotBeInjectedIntoSnapshots() {
        assertThrows(BizException.class, () -> Json.read("{\"changing\":true}", IntentProposal.class));
        assertThrows(BizException.class, () -> Json.read("{\"empty\":false}", TripChanges.class));
        assertThrows(BizException.class, () -> Json.read("{\"calls\":[],\"message\":\"x\"}", ActionData.class));
    }

    @Test
    void serializingARunDoesNotReadTheUsageStore() {
        GraphRun.UsageStore usage = new GraphRun.UsageStore() {
            public String getName() { return "test"; }
            @Override public ExecutionBudget.Image loadUsage(String runId) { return fail("不应读取用量"); }
            @Override public void saveUsage(String runId, ExecutionBudget.Image image) { fail("不应写入用量"); }
        };
        GraphRun run = new GraphRun("session", 2, "run", null, null, null, new AtomicBoolean(), usage);
        Map<String, Object> json = fields(run);
        assertEquals("session", json.get("session_id"));
        assertFalse(json.containsKey("saved_usage"));
        assertFalse(json.containsKey("config"));
        assertFalse(json.containsKey("resume"));
    }

}
