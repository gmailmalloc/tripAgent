package trip;

import org.junit.jupiter.api.Test;
import trip.client.dto.AgentSnapshot;
import trip.client.json.Json;
import trip.domain.booking.BookingDecision;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.TripChanges;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class DomainJsonTest {
    @Test void persistedDayPlanKeepsOnlySourceFields() {
        AgentSnapshot snap=TeachingScenario.planned();
        assertEquals(snap,Json.read(json(snap),AgentSnapshot.class));
        assertFalse(map(at(fields(snap),"/state/trip")).containsKey("product"));
        assertFalse(map(at(fields(snap),"/state/ticket")).containsKey("query"));
        assertEquals("economy",at(fields(snap),"/state/plan/hotel_tier"));
    }
    @Test void missingAndNullAreNotExplicitConsent() {
        for (String raw : new String[]{"{\"quote_id\":\"q\"}","{\"quote_id\":\"q\",\"approved\":null}","{\"approved\":true}"})
            assertThrows(BizException.class,()->Json.read(raw,BookingDecision.class));
        assertFalse(Json.read("{\"quote_id\":\"q\",\"approved\":false}",BookingDecision.class).isApproved());
    }
    @Test void mcpRequiresAvailabilityPriceAndReservationFlag() {
        for (String key : new String[]{"available","reserved","unit_cny"}) {
            java.util.Map<String,Object> data=fields(TeachingScenario.planned().getState().getTicket());
            data.remove(key);
            assertThrows(BizException.class,()->Json.read(json(data),TicketAvailability.class));
            data.put(key,null);
            assertThrows(BizException.class,()->Json.read(json(data),TicketAvailability.class));
        }
    }
    @Test void invalidOrUnrecognizedConditionsFailClosed() {
        for (String raw : new String[]{"{\"qty\":2.5}","{\"days\":0,\"days\":1}","{\"qty\":\"2\"}",
                "{\"price\":2}","{\"budget\":100}{}","{\"start_date\":\"2027-02-30\"}"})
            assertThrows(BizException.class,()->Json.read(raw,TripChanges.class));
    }

    @Test
    void flatTripFormatRoundTripsWithoutExposingAggregateInternals() {
        AgentSnapshot snapshot = TeachingScenario.planned();
        String encoded = json(snapshot);
        assertFalse(encoded.contains("\"requirement\""));
        assertFalse(encoded.contains("\"storage_version\""));
        assertEquals(json(snapshot.getState().getTrip()), json(snapshot.getState().restoreTrip()));
        Map<String, Object> trip = map(at(fields(snapshot), "/state/trip"));
        assertEquals(Arrays.asList("trip_id", "version", "destination", "start_date",
                "days", "qty", "budget", "ticket_name", "ticket_day", "schedule"),
                new ArrayList<>(trip.keySet()));
        assertEquals(snapshot.getState().restoreTrip(), Json.read(encoded, AgentSnapshot.class).getState().restoreTrip());
    }
}
