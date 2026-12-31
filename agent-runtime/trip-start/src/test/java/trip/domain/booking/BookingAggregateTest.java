package trip.domain.booking;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.OfflineBeans;
import trip.TeachingScenario;
import trip.client.dto.AgentSnapshot;
import trip.domain.ticket.TicketAvailability;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import static org.junit.jupiter.api.Assertions.*;

class BookingAggregateTest {
    private final AgentSnapshot initial = TeachingScenario.planned();
    private final AgentSnapshot.State s = initial.getState();
    private final BookingQuote q = TeachingScenario.quote(initial);

    private Booking decide(Booking booking, String id, boolean approve) {
        return booking.decide(new BookingDecision(id, approve), () -> s.restoreTrip().bookableSnapshot(OfflineBeans.policy()));
    }

    @Test void aQuoteHasExactlyOneTerminalDecision() {
        for(boolean approved : new boolean[]{true,false}) {
            Booking done=decide(Booking.restore(q,null),q.getQuoteId(),approved);
            assertNull(done.getPending());
            assertEquals(approved ? 640 : 0,done.getOrder().getTotalCny());
            assertThrows(BizException.class,()->decide(done,q.getQuoteId(),true));
        }
    }
    @Test void expiredQuoteCanOnlyBeCancelled() {
        BookingQuote expired=new BookingQuote(q.getQuoteId(),1,q.getTripId(),q.getVersion(),q.getDestination(),
                q.getCheckIn(),q.getNights(),q.getQty(),q.getHotel(),q.getProduct(),q.getDate(),440,200,640);
        Booking waiting=Booking.restore(expired,null);
        assertThrows(BizException.class,()->decide(waiting,q.getQuoteId(),true));
        assertEquals(OrderStatus.DECLINED,decide(waiting,q.getQuoteId(),false).getOrder().getStatus());
    }
    @Test void wrongIdOrChangedItineraryCannotBeConfirmed() {
        Booking booking=Booking.restore(q,null);
        assertThrows(BizException.class,()->decide(booking,"other",true));
        Trip changed = s.restoreTrip().update(new TripChanges(null, null, null, 4, null, null, null));
        assertThrows(BizException.class, () -> booking.decide(new BookingDecision(q.getQuoteId(), true),
                () -> changed.bookableSnapshot(OfflineBeans.policy())));
    }

    @Test void soldOutOrMissingEvidenceBlocksQuote() {
        Trip missing = s.restoreTrip().clearAvailability();
        assertThrows(BizException.class, () -> missing.bookableSnapshot(OfflineBeans.policy()));
        TicketAvailability unavailable = new TicketAvailability(q.getProduct(), q.getDate(), "全天", 2, false, 100, false);
        assertThrows(BizException.class, () -> missing.recordAvailability(unavailable).bookableSnapshot(OfflineBeans.policy()));
        assertThrows(BizException.class, () -> Booking.open(s.restoreTrip().bookableSnapshot(OfflineBeans.policy()),
                OfflineBeans.policy().getQuoteSeconds(), null, q));
    }

    @Test
    void sameVersionDifferentHotelRequiresNewQuote() {
        TravelPolicy policy = OfflineBeans.policy();
        Trip initial = s.restoreTrip();
        Trip expanded = initial.update(new TripChanges(null, null, null, null, 1000, null, null));
        Trip economy = expanded.evaluate(policy, HotelTier.ECONOMY);
        Trip comfort = expanded.evaluate(policy, HotelTier.COMFORT);
        assertEquals(economy.getVersion(), comfort.getVersion());
        assertEquals(640, economy.getPlan().getTotalCny());
        assertEquals(920, comfort.getPlan().getTotalCny());
        Booking pending = Booking.open(economy.bookableSnapshot(policy), policy.getQuoteSeconds(), null, null);
        BookingDecision yes = new BookingDecision(pending.getQuoteId(), true);
        BizException rejected = assertThrows(BizException.class,
                () -> pending.decide(yes, () -> comfort.bookableSnapshot(policy)));
        assertEquals(409, rejected.getStatus());
        assertEquals(640, pending.decide(yes, () -> economy.bookableSnapshot(policy)).getOrder().getTotalCny());
    }

    @Test
    void cancellationAndWrongReferenceDoNotAskForPricing() {
        Booking waiting = Booking.restore(q, null);
        assertThrows(BizException.class, () -> waiting.decide(new BookingDecision("other", true),
                () -> fail("无效报价不得触发复核")));
        Booking declined = waiting.decide(new BookingDecision(q.getQuoteId(), false),
                () -> fail("取消时不应检查价格或余票"));
        assertEquals(OrderStatus.DECLINED, declined.getOrder().getStatus());
        assertFalse(declined.isTripLocked());
    }
}
