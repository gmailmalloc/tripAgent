package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.application.intent.ValidatedIntent;
import trip.application.routing.ExecutionDecision;
import trip.application.tool.ToolExecutor.Outcome;
import trip.application.tool.ToolExecutor;
import trip.application.tool.TripTools.RestaurantOptions;
import trip.client.dto.AgentSnapshot;
import trip.domain.dining.Restaurant;
import trip.domain.gateway.TravelGateway;
import trip.domain.hotel.HotelOffer;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Attraction;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;
import trip.infrastructure.gatewayimpl.SimulatedTravelGateway;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;
import static trip.client.json.Json.read;

@Timeout(10)
class ParallelToolTest {
    private static ToolExecutionRequest call(String id, String name, String args) {
        return ToolExecutionRequest.builder().id(id).name(name).arguments(args).build();
    }

    private static AgentContext context() {
        Trip trip = Trip.empty().update(read("{\"destination\":\"杭州\",\"days\":3,\"qty\":2,\"start_date\":\"2027-04-16\",\n" +
                " \"ticket_name\":\"特展\",\"ticket_day\":2}\n", TripChanges.class));
        AgentSnapshot snapshot = new AgentSnapshot(new AgentSnapshot.State(trip, null, null, null, List.of()), null);
        Thread owner = Thread.currentThread();
        return OfflineBeans.context(snapshot, event -> assertSame(owner, Thread.currentThread()));
    }

    @Test void independentQueriesOverlapButCommitOnceInRequestOrder() throws Exception {
        AgentContext c = context();
        AtomicInteger visits = new AtomicInteger();
        CountDownLatch ticketStarted = new CountDownLatch(1);
        CountDownLatch hotelStarted = new CountDownLatch(1);
        ToolExecutor tools = OfflineBeans.tools(c, new TravelGateway() {
            private void await(CountDownLatch latch) {
                try {
                    assertTrue(latch.await(3, TimeUnit.SECONDS), "两项查询必须并发");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }

            @Override public TicketAvailability tickets(TicketQuery query) {
                visits.incrementAndGet();
                ticketStarted.countDown();
                await(hotelStarted);
                return OfflineBeans.policy().check(query);
            }

            @Override public List<HotelOffer> hotels(Trip trip) {
                await(ticketStarted);
                hotelStarted.countDown();
                return OfflineBeans.travel(OfflineBeans.policy()::check).hotels(trip);
            }

            @Override public List<Restaurant> restaurants(String city,String taste) { return fail(); }
            @Override public List<Attraction> attractions(String city) { return fail(); }
        });
        List<ToolExecutionResultMessage> results = tools.executeBatch(List.of(
                call("a", "check_tickets", "{}"),
                call("b", "search_hotels", "{}"),
                call("c", "check_tickets", "{ }"),
                call("d", "check_tickets", "{\"price\":0}")), 5000);
        assertEquals(List.of("a", "b", "c", "d"), results.stream().map(ToolExecutionResultMessage::id).toList());
        assertEquals(1, visits.get());
        assertEquals(2, c.getTicket().getQty());
        assertEquals(results.get(0).text(), results.get(2).text());
        assertEquals("REJECTED", object(results.get(3).text()).get("status"));
        assertEquals(2, c.getGuard().getImage().getReads().size());
        assertEquals(List.of("查询模拟余票","查询酒店","查询模拟余票（复用）","查询模拟余票"),
                c.getImage().getSteps().stream().map(step -> step.getLabel()).toList());
        List<ToolExecutionResultMessage> cached = tools.executeBatch(List.of(call("e", "check_tickets", "{}")), 5000);
        assertEquals(results.get(0).text(), cached.get(0).text());
        assertEquals(1, visits.get());
    }

    @Test void timeoutCancelsWorkerAndDoesNotPublishPartialBatch() throws Exception {
        AgentContext c = context();
        CountDownLatch cancelled = new CountDownLatch(1);
        ToolExecutor tools = OfflineBeans.tools(c, OfflineBeans.travel(q -> {
            try {
                new CountDownLatch(1).await();
                throw new AssertionError("应收到取消");
            } catch (InterruptedException expected) {
                cancelled.countDown();
                Thread.currentThread().interrupt();
                throw new IllegalStateException(expected);
            }
        }));
        BizException failure = assertThrows(BizException.class, () -> tools.executeBatch(List.of(
                call("a", "search_hotels", "{}"), call("b", "check_tickets", "{}")), 500));
        assertEquals(408, failure.getStatus());
        assertEquals(BizException.Kind.TURN_LIMIT, failure.getKind());
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
        assertNull(c.getTicket());
        assertTrue(c.getImage().getSteps().isEmpty());
        assertTrue(c.getGuard().getImage().getReads().isEmpty());
    }

    @Test void callerInterruptionCancelsEvenASingleOutstandingLookup() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        ExecutorService owner = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> task = owner.submit(() -> {
                AgentContext c = context();
                ToolExecutor tools = OfflineBeans.tools(c, OfflineBeans.travel(q -> {
                    started.countDown();
                    try {
                        new CountDownLatch(1).await();
                        throw new AssertionError("应收到取消");
                    } catch (InterruptedException expected) {
                        stopped.countDown();
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(expected);
                    }
                }));
                assertThrows(InterruptedException.class, () ->
                        tools.executeBatch(List.of(call("a", "check_tickets", "{}")), 5000));
                assertNull(c.getTicket());
                assertTrue(c.getGuard().getImage().getReads().isEmpty());
                return true;
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            owner.shutdownNow();
            assertTrue(task.get(2, TimeUnit.SECONDS));
            assertTrue(stopped.await(2, TimeUnit.SECONDS));
        } finally {
            owner.shutdownNow();
        }
    }

    @Test void supplierFailureIsNotAToolArgumentErrorAndNeverCommitsSiblingResults() {
        AgentContext c = context();
        SimulatedTravelGateway supplier = OfflineBeans.travel(q -> {
            throw new BizException(503, "票务暂时不可用", BizException.Kind.TRANSIENT);
        });
        ToolExecutor tools = OfflineBeans.tools(c, supplier);
        ToolExecutionRequest call = call("ticket", "check_tickets", "{}");
        BizException failure = assertThrows(BizException.class, () ->
                tools.executeBatch(List.of(call("hotel", "search_hotels", "{}"), call), 5000));
        assertEquals(BizException.Kind.TRANSIENT, failure.getKind());
        assertTrue(c.getGuard().getImage().getReads().isEmpty());
        assertTrue(c.getImage().getSteps().isEmpty());
        assertEquals(BizException.Kind.TRANSIENT, assertThrows(BizException.class, () -> tools.execute(call)).getKind());
    }

    @Test void mixedWritesAndUnapprovedQueriesCannotLeakThroughParallelPath() throws Exception {
        AgentContext c = context();
        IntentProposal proposal = read("{\"type\":\"CREATE_TRIP\"}", IntentProposal.class);
        ValidatedIntent intent = new ValidatedIntent(proposal, c.getTrip(), c.getSummary().getMemory(), null);
        c.accept(new ExecutionDecision(ExecutionDecision.Mode.AGENT, null, intent, Set.of("search_hotels")));
        ToolExecutor tools = OfflineBeans.tools(c, OfflineBeans.travel(q -> fail("不应调用未授权的供应商")));
        ToolExecutionRequest query = call("a", "search_hotels", "{}");
        List<ToolExecutionResultMessage> mixed = tools.executeBatch(List.of(query, call("b","preview_quote","{}")), 5000);
        assertTrue(mixed.stream().allMatch(r -> "REJECTED".equals(object(r.text()).get("status"))));
        assertTrue(c.getGuard().getImage().getReads().isEmpty());
        List<ToolExecutionResultMessage> result = tools.executeBatch(List.of(query, call("c", "check_tickets","{}")), 5000);
        assertEquals(2, list(object(result.get(0).text()).get("hotels")).size());
        assertEquals("REJECTED", object(result.get(1).text()).get("status"));
        assertNull(c.getTicket());
    }

    @Test void recommendationsHaveNoSchedulingOrPricingSideEffects() throws Exception {
        AgentContext c = context();
        ToolExecutor tools = OfflineBeans.tools(c, OfflineBeans.travel(OfflineBeans.policy()::check));
        Trip before = c.getTrip();
        List<Outcome<?>> batch = tools.executeBatchWithResults(List.of(
                call("one", "find_restaurants", "{}"), call("two", "find_restaurants", "{}"),
                call("invalid","find_restaurants","{\"day\":2}")), 5000);
        assertEquals(1,c.getGuard().getImage().getReads().size());
        for (int i=0;i<2;i++) {
            RestaurantOptions r = assertInstanceOf(RestaurantOptions.class, batch.get(i).getValue());
            assertEquals("龙井虾仁", r.getCandidates().get(0).getSpecialty());
            assertEquals(List.of("name","specialty","flavor"),List.copyOf(fields(r.getCandidates().get(0)).keySet()));
        }
        assertSame(before.getRequirement(), c.getTrip().getRequirement());
        assertSame(before.getSchedule(), c.getTrip().getSchedule());
        assertEquals(before.itinerary(), c.getTrip().itinerary());
        assertEquals(before.getTicket(), c.getTrip().getTicket());
        assertEquals("龙井虾仁", c.getTrip().getRestaurants().get(0).getSpecialty());
        assertNull(c.getPlan());
        assertTrue(batch.get(2).isRejected());
        assertThrows(BizException.class,batch.get(2)::requireSuccess);
    }
}
