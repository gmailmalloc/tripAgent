package trip.domain.booking;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.OfflineBeans;
import trip.TeachingScenario;
import trip.client.dto.AgentSnapshot;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.TripChanges;

import static org.junit.jupiter.api.Assertions.*;

class BookingAggregateTest {
    private final AgentSnapshot initial = TeachingScenario.planned();
    private final AgentSnapshot.State s = initial.getState();
    private final BookingQuote q = TeachingScenario.quote(initial);

    private Booking decide(Booking booking, String id, boolean approve) {
        return booking.decide(OfflineBeans.policy(), s.getTrip(), s.getPlan(), s.getTicket(), new BookingDecision(id,approve));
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
        assertThrows(BizException.class,()->booking.decide(OfflineBeans.policy(), s.getTrip().update(
                new TripChanges(null,null,null,4,null,null,null)),s.getPlan(),s.getTicket(),new BookingDecision(q.getQuoteId(),true)));
    }
    @Test void soldOutOrMissingEvidenceBlocksQuote() {
        assertThrows(BizException.class,()->Booking.open(OfflineBeans.policy(), s.getTrip(),s.getPlan(),null,null,null));
        TicketAvailability unavailable=new TicketAvailability(q.getProduct(),q.getDate(),"全天",2,false,100,false);
        assertThrows(BizException.class,()->Booking.open(OfflineBeans.policy(), s.getTrip(),s.getPlan(),unavailable,null,null));
        assertThrows(BizException.class,()->Booking.open(OfflineBeans.policy(), s.getTrip(),s.getPlan(),s.getTicket(),null,q));
    }
}
