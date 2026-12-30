package trip.application.graph;

import org.junit.jupiter.api.Test;
import trip.client.json.Json;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class TravelStateTest {
    @Test
    void updateFreezesTheFrameAndKeepsTheExistingCheckpointShape() throws IOException {
        TurnFrame frame = new TurnFrame();
        frame.runId = "run-1";
        frame.decisions = 3;
        String snapshot = Json.stringify(frame);
        TravelState.Update update = new TravelState.Update(frame, TravelState.Stage.TOOLS);

        frame.decisions++;
        assertEquals(2, update.asMap().size());
        assertEquals(snapshot, update.asMap().get("frame"));
        assertEquals("TOOLS", update.asMap().get("next"));

        TravelState.Codec codec = new TravelState.Codec();
        TravelState restored = codec.readDataFromString(codec.writeDataAsString(new TravelState(update.asMap())));
        assertEquals("TOOLS", restored.getNext());
        assertEquals(3, restored.getFrame().decisions);
        assertEquals("run-1", restored.getFrame().runId);
    }
}
