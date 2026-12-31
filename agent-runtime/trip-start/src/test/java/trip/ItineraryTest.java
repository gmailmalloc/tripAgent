package trip;

import org.junit.jupiter.api.Test;
import trip.client.json.Json;
import trip.domain.dining.Restaurant;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.*;
import trip.domain.trip.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ItineraryTest {
    @Test void oneBudgetAndTwoIndependentTrials() {
        Trip trip = TeachingScenario.trip();
        TripEvaluation first = TripEvaluationService.evaluate(OfflineBeans.policy(), trip,HotelTier.COMFORT);
        assertEquals(720,first.getHotelCny());
        assertEquals(200,first.getTicketCny());
        assertEquals(120,first.getExcessCny());
        assertFalse(first.isFeasible());
        TripEvaluation second=TripEvaluationService.evaluate(OfflineBeans.policy(), trip,HotelTier.ECONOMY);
        assertEquals(640,second.getTotalCny());
        assertTrue(second.isFeasible());
        assertEquals(920, first.getTotalCny());
    }
    @Test void cannotForgeDaysOrTicketDay() {
        Trip t=TeachingScenario.trip();
        assertThrows(BizException.class,()->t.withSchedule(List.of()));
        assertThrows(BizException.class,()->t.withSchedule(List.of(new DayPlan(1,List.of("特展")),
                new DayPlan(2,List.of("西湖")),new DayPlan(3,List.of("河坊街")))));
        assertThrows(BizException.class,()->t.withSchedule(List.of(new DayPlan(1,List.of("西湖")),
                new DayPlan(2,List.of("特展")),new DayPlan(2,List.of("西湖")))));
    }
    @Test void immutableAndVersioned() {
        Trip t=TeachingScenario.trip();
        assertSame(t,t.withSchedule(t.getSchedule()));
        assertEquals(t,Json.read(Json.stringify(t),Trip.class));
        assertThrows(UnsupportedOperationException.class,()->t.getSchedule().clear());
        assertThrows(UnsupportedOperationException.class,()->t.getSchedule().get(0).getAttractions().clear());
        Trip n=t.update(new TripChanges(null,null,null,3,null,null,null));
        assertEquals(t.getVersion()+1,n.getVersion());
        assertEquals(t.getSchedule(),n.getSchedule());
        assertEquals(2,t.getQty());
        assertTrue(t.update(new TripChanges("成都",null,null,null,null,null,null)).getSchedule().isEmpty());
    }
    @Test void oneDayHasNoHotelCost() {
        Trip t=Trip.empty().update(new TripChanges("武汉",null,1,2,0,null,null))
                .withSchedule(List.of(new DayPlan(1,List.of("东湖"))));
        assertEquals(0,TripEvaluationService.evaluate(OfflineBeans.policy(), t,null).getTotalCny());
    }
    @Test void rejectsInvalidConditions() {
        for(String s:List.of("{\"qty\":0}","{\"days\":32}","{\"budget\":-10}","{\"ticket_day\":5,\"days\":2}"))
            assertThrows(BizException.class,()->Trip.empty().update(Json.read(s,TripChanges.class)));
    }

    @Test
    void editsInvalidateOnlyFactsThatDependOnTheChangedConditions() {
        Trip before = TeachingScenario.planned().getState().restoreTrip()
                .recommend(Collections.singletonList(new Restaurant("湖畔小馆", "龙井虾仁", "清淡")));
        Trip budget = before.update(new TripChanges(null, null, null, null, 1000, null, null));
        assertNull(budget.getPlan());
        assertSame(before.getTicket(), budget.getTicket());
        assertEquals(before.getSchedule(), budget.getSchedule());
        Trip adopted = before.adopt(budget.itinerary(), OfflineBeans.policy());
        assertEquals(640, adopted.getPlan().getTotalCny());
        assertSame(before.getTicket(), adopted.getTicket());
        Trip moved = adopted.update(new TripChanges("苏州", null, null, null, null, null, null));
        assertTrue(moved.getRestaurants().isEmpty());
        assertTrue(moved.getSchedule().isEmpty());
        assertNull(moved.getTicket());
        assertNull(moved.getPlan());
        assertEquals(1, before.getRestaurants().size());
        assertThrows(UnsupportedOperationException.class, () -> before.getRestaurants().clear());
        assertThrows(BizException.class, () -> moved.adopt(budget, OfflineBeans.policy()));
    }

    @Test
    void forgedPriceCannotBeSavedOrUsedForAQuote() {
        Trip trip = TeachingScenario.planned().getState().restoreTrip();
        TripEvaluation valid = trip.getPlan();
        TripEvaluation forged = new TripEvaluation(valid.getVersion(), valid.getHotel(), valid.getHotelTier(),
                1, 200, 201, 0, true);
        Trip attempt = Trip.restore(trip.itinerary(), forged, trip.getTicket(), trip.getRestaurants());
        assertThrows(BizException.class, () -> attempt.verifyForStorage(OfflineBeans.policy()));
        assertThrows(BizException.class, () -> attempt.bookableSnapshot(OfflineBeans.policy()));
    }

    @Test
    void candidateCannotSupplyAnotherTripOrInjectTicketEvidence() {
        Trip original = TeachingScenario.planned().getState().restoreTrip();
        TravelPolicy policy = OfflineBeans.policy();
        Trip other = TeachingScenario.trip();
        assertThrows(BizException.class, () -> original.evaluateCandidate(other, policy, HotelTier.COMFORT));
        Trip unchecked = original.clearAvailability();
        Trip selected = unchecked.evaluateCandidate(original, policy, HotelTier.ECONOMY);
        assertNull(selected.getTicket());
        assertEquals(640, selected.getPlan().getTotalCny());
        assertThrows(BizException.class, () -> selected.bookableSnapshot(policy));
    }
}
