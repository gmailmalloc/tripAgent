package trip.infrastructure.gatewayimpl;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.TeachingScenario;
import trip.client.config.RuntimeFiles;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingDecision;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.planning.TripEvaluationService;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Trip;
import trip.infrastructure.mcp.TicketMcp;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SimulationCatalogTest {
    private final String defaults = RuntimeFiles.defaults("catalog.json");

    @Test void cityAliasesAndCuisineComeFromTheCatalog() {
        SimulationCatalog custom = SimulationCatalog.parse(defaults.replace("杭州","泉州")
                .replace("素食","闽南菜").replace("龙井豆腐","姜母鸭").replace("西湖","开元寺"));
        assertEquals("开元寺",custom.attractions("泉州市").get(0).getName());
        assertEquals("姜母鸭",custom.restaurants("泉州","闽南菜").get(0).getSpecialty());
        assertEquals("杭州城市公园",custom.attractions("杭州").get(0).getName());
        assertThrows(IllegalArgumentException.class, () -> SimulationCatalog.parse(defaults.replace("成都","杭州")));
    }

    @Test void pricingAvailabilityAndBookingUseTheSameOverrides() {
        TravelPolicy policy = SimulationCatalog.parse(defaults.replace("220","190")
                .replace("100","75").replace("300","90")).getPolicy();
        Trip trip = TeachingScenario.trip();
        TicketQuery query = TicketQuery.from(trip);
        TicketAvailability ticket = TicketMcp.check(policy,query);
        assertTrue(ticket.isAvailable());
        assertEquals(75,ticket.getUnitCny());
        TripEvaluation plan = TripEvaluationService.evaluate(policy,trip,HotelTier.ECONOMY);
        assertEquals(380,plan.getHotelCny());
        assertEquals(150,plan.getTicketCny());
        long start = Instant.now().getEpochSecond();
        Trip ready = Trip.restore(trip, plan, ticket, null);
        Booking booking = Booking.open(ready.bookableSnapshot(policy), policy.getQuoteSeconds(), null, null);
        assertEquals(530,booking.getQuote().getTotalCny());
        assertTrue(booking.getQuote().getExpiresAt() >= start + 90);
        assertTrue(booking.getQuote().getExpiresAt() <= Instant.now().getEpochSecond() + 90);
        BookingDecision yes = new BookingDecision(booking.getQuoteId(),true);
        assertEquals(530,booking.decide(yes, () -> ready.bookableSnapshot(policy)).getOrder().getTotalCny());
        TravelPolicy changed = SimulationCatalog.parse(defaults).getPolicy();
        assertThrows(BizException.class, () -> booking.decide(yes, () -> ready.bookableSnapshot(changed)));
        assertFalse(booking.decide(new BookingDecision(booking.getQuoteId(), false),
                () -> ready.bookableSnapshot(changed)).isTripLocked());
    }

    @Test void stockMatchesExactProductAndFallsBackToItemThenCapacity() {
        TravelPolicy policy = SimulationCatalog.parse(defaults.replace("热门特展", "杭州 · 特展")
                .replace("\"capacity\": 10", "\"capacity\": 3")).getPolicy();
        TicketQuery query = TicketQuery.from(TeachingScenario.trip());
        assertFalse(TicketMcp.check(policy,query).isAvailable());
        assertTrue(policy.check(new TicketQuery("苏州 · 特展",query.getDate(),query.getSession(),3)).isAvailable());
        assertFalse(policy.check(new TicketQuery("苏州 · 特展",query.getDate(),query.getSession(),4)).isAvailable());
        assertTrue(policy.check(new TicketQuery("杭州 · 特展联票",query.getDate(),query.getSession(),2)).isAvailable());
    }
}
