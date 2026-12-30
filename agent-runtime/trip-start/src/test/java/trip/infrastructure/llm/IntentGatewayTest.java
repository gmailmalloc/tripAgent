package trip.infrastructure.llm;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.application.intent.IntentProposal;
import static org.junit.jupiter.api.Assertions.*;

class IntentGatewayTest {
    @Test void supportsPlainOrFencedObjects() {
        String s = "{\"type\":\"QUERY\",\"queries\":[\"TOTAL\"]}";
        assertEquals(IntentProposal.Type.QUERY,LangChain4jIntentGateway.decode(s,"{}").getType());
        assertEquals(LangChain4jIntentGateway.decode(s,"{}"),
                LangChain4jIntentGateway.decode("```json\n"+s+"\n```","{}"));
    }

    @Test void correctionIdentifiesInvalidFieldWithoutEchoingTheValue() {
        String prefix = "{\"type\":\"CREATE_TRIP\",\"changes\":{";
        BizException number = assertThrows(BizException.class, () ->
                LangChain4jIntentGateway.decode(prefix + "\"qty\":\"confidential\"}}","{}"));
        assertTrue(number.getMessage().contains("changes.qty"));
        assertTrue(number.getMessage().contains("整数"));
        assertFalse(number.getMessage().contains("confidential"));
        BizException nested = assertThrows(BizException.class, () ->
                LangChain4jIntentGateway.decode(prefix + "\"hotel_tier\":\"comfort\"}}","{}"));
        assertTrue(nested.getMessage().contains("changes.hotel_tier"),nested.getMessage());
        BizException field = assertThrows(BizException.class, () ->
                LangChain4jIntentGateway.decode("{\"evidence\":[{\"field\":\"invalid\"}]}","{}"));
        assertTrue(field.getMessage().contains("CHANGE_SCHEDULE"),field.getMessage());
        BizException effect = assertThrows(BizException.class, () -> LangChain4jIntentGateway.decode(
                "{\"evidence\":[{\"field\":\"TICKET_NAME\",\"effect\":\"CHANGE_TICKET\"}]}","{}"));
        assertTrue(effect.getMessage().contains("evidence[0].effect"));
        assertTrue(effect.getMessage().contains("ALLOW"));
        BizException evidence = assertThrows(BizException.class, () ->
                LangChain4jIntentGateway.decode("{\"evidence\":[{\"value\":3}]}","{}"));
        assertTrue(evidence.getMessage().contains("evidence[0].value"),evidence.getMessage());
    }

    @Test void refusesUnknownActionsAndFields() {
        for (String invalid : new String[]{"{\"type\":\"PAY\"}", "{\"type\":\"QUERY\",\"approved\":true}",
                "{\"type\":\"MODIFY_TRIP\",\"changes\":{\"budget\":\"900\"}}", "{}{}"})
            assertThrows(BizException.class, () -> LangChain4jIntentGateway.decode(invalid,"{}"));
    }
}
