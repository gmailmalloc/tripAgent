package trip;

import org.junit.jupiter.api.Test;
import trip.client.dto.SessionRequest;
import trip.application.graph.ActionData;
import trip.application.intent.IntentProposal;
import trip.application.service.SessionView;
import trip.bootstrap.TripProperties;
import trip.client.dto.AgentResult;
import trip.client.dto.ConversationSummary;
import trip.client.json.Json;
import trip.infrastructure.llm.ModelConfig;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class RuntimeAccessorsTest {
    @Test
    void javaBeansFindsReadOnlyPropertiesAcrossModules() throws IntrospectionException {
        assertProperty(AgentResult.class, "snapshot", "getSnapshot");
        assertProperty(SessionView.class, "updatedAt", "getUpdatedAt");
        assertProperty(ModelConfig.class, "endpoint", "getEndpoint");
        assertProperty(TripProperties.Llm.class, "intentJson", "isIntentJson");
        assertProperty(SessionRequest.class, "approved", "getApproved");
    }

    private static void assertProperty(Class<?> type, String name, String getter) throws IntrospectionException {
        PropertyDescriptor property = Arrays.stream(Introspector.getBeanInfo(type, Object.class).getPropertyDescriptors())
                .filter(p -> name.equals(p.getName()))
                .findFirst().orElseThrow(() -> new AssertionError(type.getName() + "." + name));
        assertEquals(getter, property.getReadMethod().getName());
        assertNull(property.getWriteMethod());
        assertThrows(NoSuchMethodException.class, () -> type.getMethod(name));
    }

    @Test
    void derivedPropertiesAreNotPersistedInCheckpoints() {
        String raw = "{\"text\":\"继续规划\",\"calls\":[]}";
        ActionData action = Json.read(raw, ActionData.class);
        assertEquals("继续规划", action.getMessage().text());
        assertEquals(object(raw), fields(action));

        IntentProposal proposal = Json.read("{\"type\":\"MODIFY_TRIP\",\"changes\":{\"qty\":3}}",
                IntentProposal.class);
        assertEquals(3, proposal.getChanges().getQty().intValue());
        Map<String, Object> saved = fields(proposal);
        assertFalse(saved.containsKey("changing"));
        assertFalse(saved.containsKey("remembering"));
        assertFalse(saved.containsKey("edit_day"));
        assertEquals(proposal, Json.read(json(saved), IntentProposal.class));

        ConversationSummary summary = ConversationSummary.empty(2);
        assertEquals(2, summary.getCoveredMessages());
        assertFalse(fields(summary).containsKey("legacy_hints"));
    }
}
