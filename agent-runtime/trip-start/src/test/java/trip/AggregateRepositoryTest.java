package trip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ChatSession;
import trip.client.json.Json;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingDecision;
import trip.domain.booking.OrderStatus;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;
import trip.domain.trip.TripRepository.StoredTrip;
import trip.infrastructure.persistence.SessionStore;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class AggregateRepositoryTest {
    @TempDir Path directory;

    private Path file() { return directory.resolve("trips.db"); }
    private Connection open() throws SQLException { return DriverManager.getConnection("jdbc:sqlite:" + file()); }

    private static Trip itinerary() {
        AgentSnapshot.State s = TeachingScenario.planned().getState();
        return s.restoreTrip();
    }

    private static AgentSnapshot snapshot(Trip plan, Booking booking) {
        return new AgentSnapshot(AgentSnapshot.State.from(plan, booking.getOrder(),
                Collections.emptyList(), null), booking.getPending());
    }

    private String scalar(String sql) throws SQLException {
        try (Connection db = open(); Statement query = db.createStatement(); ResultSet row = query.executeQuery(sql)) {
            assertTrue(row.next());
            return row.getString(1);
        }
    }

    private void legacy(String data) throws SQLException {
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated_at REAL NOT NULL,"
                    + "version INTEGER NOT NULL, data TEXT NOT NULL)");
            try (PreparedStatement save = db.prepareStatement("INSERT INTO sessions VALUES('old','成都',10.5,7,?)")) {
                save.setString(1, data);
                save.executeUpdate();
            }
        }
    }

    @Test void learningVersionRefusesToRewriteOldDatabases() throws Exception {
        legacy("original");
        assertThrows(RuntimeException.class, () -> OfflineBeans.store(file()));
        assertEquals("original", scalar("SELECT data FROM sessions WHERE id='old'"));
        assertEquals("0", scalar("SELECT COUNT(*) FROM sqlite_master WHERE name IN ('trips','bookings')"));
    }

    @Test void writeFailureRollsBackAllThreeRoots() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession start = store.create();
        Trip plan = itinerary();
        Booking pending = Booking.open(plan.bookableSnapshot(OfflineBeans.policy()),
                OfflineBeans.policy().getQuoteSeconds(), null, null);
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TRIGGER fail BEFORE INSERT ON bookings BEGIN SELECT RAISE(ABORT, '模拟故障'); END");
        }
        ChatSession next = start.next("报价", 1, 2, new AgentResult(snapshot(plan,pending),
                "模拟报价", Collections.emptyList()));
        assertThrows(SQLException.class, () -> store.commit(next));
        assertEquals(0, store.get(start.getId()).getVersion());
        assertEquals("0", scalar("SELECT COUNT(*) FROM trips"));
        assertEquals("0", scalar("SELECT COUNT(*) FROM bookings"));
        assertTrue(store.get(start.getId()).getMessages().isEmpty());
    }

    @Test void independentRepositoriesEnforceOwnershipAndVersions() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession a = store.create();
        ChatSession b = store.create();
        Trip plan = itinerary();
        String id = plan.getTripId();
        Booking pending = Booking.open(plan.bookableSnapshot(OfflineBeans.policy()),
                OfflineBeans.policy().getQuoteSeconds(), null, null);
        store.transactional((sessions, trips, bookings) -> {
            trips.save(a.getId(), plan, -1);
            bookings.save(a.getId(), pending, -1);
            return null;
        });
        StoredTrip loaded = store.transactional((sessions, trips, bookings) -> trips.load(id));
        Trip read = loaded.getTrip();
        assertEquals(plan, read);
        assertEquals(0, loaded.getStorageVersion());
        assertEquals(0, store.get(a.getId()).getVersion());
        assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            trips.save(b.getId(), read, 0);
            return null;
        }));
        assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            sessions.save(sessions.find(b.getId()).withHeader(b.getId(), b.getTitle(), 1, 2)
                    .withReferences(id,pending.getQuoteId()), 0);
            return null;
        }));
        assertEquals(0, store.get(b.getId()).getVersion());
        store.transactional((sessions, trips, bookings) -> {
            assertEquals(pending.getQuote(), bookings.find(pending.getQuoteId()).getQuote());
            trips.save(a.getId(), read.clearAvailability(),0);
            assertEquals(1, trips.load(id).getStorageVersion());
            assertNull(trips.find(id).getTicket());
            assertEquals(read.getVersion(), trips.find(id).getVersion());
            return null;
        });
        assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            trips.save(a.getId(),read,0);
            return null;
        }));
        Booking declined = pending.decide(new BookingDecision(pending.getQuoteId(), false),
                () -> fail("取消不应重新核价"));
        store.transactional((sessions, trips, bookings) -> {
            bookings.save(a.getId(),declined,0);
            return null;
        });
        assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            bookings.save(a.getId(),declined,0);
            return null;
        }));
        store.transactional((sessions, trips, bookings) -> {
            assertEquals(OrderStatus.DECLINED, bookings.find(pending.getQuoteId()).getOrder().getStatus());
            trips.delete(id,1);
            bookings.delete(pending.getQuoteId(),1);
            assertNull(trips.find(id));
            assertNull(bookings.find(pending.getQuoteId()));
            return null;
        });
    }

    @Test void partialDraftSurvivesRestart() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        Trip trip = Trip.empty().update(new TripChanges(null,null,null,2,1500,null,null));
        AgentSnapshot snapshot = new AgentSnapshot(new AgentSnapshot.State(trip,null,null,null,List.of()),null);
        ChatSession draft = store.commit(store.create().next("2 人",1,2,new AgentResult(snapshot,"待补充",List.of())));
        assertEquals(trip, OfflineBeans.store(file()).get(draft.getId()).getSnapshot().getState().getTrip());
    }

    @Test void independentUpdateInvalidatesPriorConversationAndCheckpointVersion() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        Trip plan = itinerary();
        AgentSnapshot snapshot = new AgentSnapshot(AgentSnapshot.State.from(plan, null, Collections.emptyList(), null), null);
        AgentResult result = new AgentResult(snapshot, "已查票", Collections.emptyList());
        ChatSession start = store.commit(store.create().next("帮我查票", 1, 2, result));
        store.transactional((sessions, trips, bookings) -> {
            StoredTrip read = trips.load(plan.getTripId());
            trips.save(start.getId(), read.getTrip().clearAvailability(), read.getStorageVersion());
            return null;
        });
        ChatSession refreshed = store.get(start.getId());
        assertEquals(start.getVersion() + 1, refreshed.getVersion());
        assertNull(refreshed.getSnapshot().getState().getTicket());
        assertEquals(start.getMessages().size(), refreshed.getMessages().size());
        ChatSession stale = start.next("继续", 3, 4, result);
        assertEquals(409, assertThrows(BizException.class, () -> store.commit(stale)).getStatus());
        assertNull(store.get(start.getId()).getSnapshot().getState().getTicket());
    }

    @Test void newItineraryCannotReuseObsoletePriceOrAvailability() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession owner = store.create();
        Trip prior = itinerary();
        Trip changed = prior.update(Json.read("{\"qty\":4}", TripChanges.class));
        assertNull(changed.getPlan());
        assertNull(changed.getTicket());
        assertEquals(409, assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            Trip stale = Trip.restore(changed, prior.getPlan(), null, prior.getRestaurants());
            trips.save(owner.getId(), stale, -1);
            return null;
        })).getStatus());
        assertEquals(409, assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
            Trip stale = Trip.restore(changed, null, prior.getTicket(), prior.getRestaurants());
            trips.save(owner.getId(), stale, -1);
            return null;
        })).getStatus());
        assertEquals("0", scalar("SELECT COUNT(*) FROM trips"));
    }

    @Test void pendingAndConfirmedBookingsProtectBothTheTripAndTheReferences() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        Trip plan = itinerary();
        Booking pending = Booking.open(plan.bookableSnapshot(OfflineBeans.policy()),
                OfflineBeans.policy().getQuoteSeconds(), null, null);
        ChatSession session = store.commit(store.create().next("申请报价", 1, 2, new AgentResult(
                snapshot(plan, pending), "待确认", Collections.emptyList())));
        String id = session.getId();
        for (int i = 0; i < 2; i++) {
            assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
                StoredTrip saved = trips.load(plan.getTripId());
                trips.save(id, saved.getTrip().clearAvailability(), saved.getStorageVersion());
                return null;
            }));
            assertThrows(BizException.class, () -> store.transactional((sessions, trips, bookings) -> {
                trip.domain.conversation.ChatSession old = sessions.find(id);
                sessions.save(old.withHeader(id, old.getTitle(), old.getVersion() + 1, old.getUpdatedAt())
                        .withReferences(null, null), old.getVersion());
                return null;
            }));
            assertEquals(plan.getTicket(), store.get(id).getSnapshot().getState().getTicket());
            assertEquals(pending.getQuote(), store.get(id).getQuote());
            if (i == 0) {
                Booking confirmed = pending.decide(new BookingDecision(pending.getQuoteId(), true),
                        () -> plan.bookableSnapshot(OfflineBeans.policy()));
                store.transactional((sessions, trips, bookings) -> {
                    bookings.save(id, confirmed, 0);
                    return null;
                });
                assertEquals(session.getVersion() + 1, store.get(id).getVersion());
                assertEquals(OrderStatus.CONFIRMED, store.get(id).getSnapshot().getState().getOrder().getStatus());
            }
        }
    }

    @Test void recommendationsAfterConfirmationDoNotInvalidateTheBooking() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession session = store.create();
        List<HangzhouRecording.Turn> turns = HangzhouRecording.turns();
        for (int i : List.of(3,15,18,5)) {
            HangzhouRecording.Turn turn=turns.get(i-1);
            AgentResult result=TeachingScenario.play(session.getSnapshot(),turn);
            session=store.commit(session.next(turn.getText(),1,2,result));
        }
        AgentSnapshot.State state=OfflineBeans.store(file()).get(session.getId()).getSnapshot().getState();
        assertEquals(640,state.getOrder().getTotalCny());
        assertEquals(OrderStatus.CONFIRMED,state.getOrder().getStatus());
        assertEquals("龙井虾仁",state.getRestaurants().get(0).getSpecialty());
    }

    @Test
    void queryUsesCommittedSnapshotWhileAnotherConnectionHoldsAWriteReservation() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession initial = store.create();
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            try {
                sql.executeUpdate("UPDATE sessions SET title='未提交的标题'");
                assertEquals(initial.getTitle(), store.get(initial.getId()).getTitle());
            } finally {
                sql.execute("ROLLBACK");
            }
        }
    }

    @Test
    void unchangedTravelAndBookingRowsAreNotRewrittenOnQuery() throws Exception {
        SessionStore store = OfflineBeans.store(file());
        ChatSession session = store.create();
        List<HangzhouRecording.Turn> turns = HangzhouRecording.turns();
        for (int n : new int[] {3, 15, 18}) {
            HangzhouRecording.Turn turn = turns.get(n - 1);
            AgentResult result = TeachingScenario.play(session.getSnapshot(), turn);
            session = store.commit(session.next(turn.getText(), n, n + 0.1, result));
        }
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TRIGGER no_trip_change BEFORE UPDATE ON trips BEGIN SELECT RAISE(ABORT,'行程被重写'); END");
            sql.execute("CREATE TRIGGER no_order_change BEFORE UPDATE ON bookings BEGIN SELECT RAISE(ABORT,'订单被重写'); END");
        }
        HangzhouRecording.Turn query = turns.get(3);
        AgentResult result = TeachingScenario.play(session.getSnapshot(), query);
        ChatSession saved = store.commit(session.next(query.getText(), 19, 19.1, result));
        assertEquals(session.getVersion() + 1, saved.getVersion());
        assertEquals(session.getTripStorageVersion(), saved.getTripStorageVersion());
        assertEquals(session.getBookingStorageVersion(), saved.getBookingStorageVersion());
    }
}
