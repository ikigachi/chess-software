package software.ulpgc.chess.matchesservice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.MatchCreationStore.CreationConflict;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCatalog;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCreationStore;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SqliteMatchCreationStoreTest {
    @TempDir Path directory;
    private final User alice = new User("alice", "Recorded Alice");
    private final User bob = new User("bob", "Recorded Bob");

    @Test void aReservationSurvivesReopeningAndRetainsItsConfirmedGameReference() {
        MatchCreation pending = openStore().reserve("first-key", "ROOM01", alice);
        assertFalse(pending.isConfirmed());

        var reopened = openStore();
        assertEquals(pending, reopened.reserve("first-key", "ROOM01", alice));
        var match = new RecordedMatch(pending.code(), "game-distinct-from-room", alice, null, Instant.EPOCH);
        MatchCreation confirmed = reopened.confirm("first-key", match);
        assertTrue(confirmed.isConfirmed());
        assertEquals("game-distinct-from-room", confirmed.gameId());

        var afterConfirmation = openStore();
        assertEquals(confirmed, afterConfirmation.confirm(pending.operationKey(), match));
        assertEquals(confirmed, afterConfirmation.reserve("first-key", "ROOM01", alice));
    }

    @Test void conflictsCannotReplaceTheRequestOrReuseAConfirmedGame() {
        var store = openStore();
        var first = store.reserve("first-key", "ROOM01", alice);
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM02", alice));
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM01", bob));
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM01", new User(alice.id(), "Changed name")));
        assertThrows(CreationConflict.class, () -> store.reserve("other-key", "ROOM01", alice));
        var aliceMatch = new RecordedMatch("ROOM01", "GAME01", alice, null, Instant.EPOCH);
        var bobMatch = new RecordedMatch("ROOM02", "GAME02", bob, null, Instant.EPOCH);
        assertThrows(CreationConflict.class, () -> store.confirm("unknown-key", aliceMatch));
        assertEquals(first, store.reserve("first-key", "ROOM01", alice));

        var confirmed = store.confirm("first-key", aliceMatch);
        var second = store.reserve("other-key", "ROOM02", bob);
        assertThrows(CreationConflict.class, () -> store.confirm("first-key",
                new RecordedMatch("ROOM01", "GAME02", alice, null, Instant.EPOCH)));
        assertThrows(CreationConflict.class, () -> store.confirm("other-key",
                new RecordedMatch("ROOM02", "GAME01", bob, null, Instant.EPOCH)));
        assertThrows(CreationConflict.class, () -> store.confirm("other-key",
                new RecordedMatch("ROOM01", "GAME02", bob, null, Instant.EPOCH)));
        assertEquals(second, store.reserve("other-key", "ROOM02", bob));
        assertEquals(confirmed, store.reserve("first-key", "ROOM01", alice));
        assertEquals("GAME02", store.confirm("other-key", bobMatch).gameId());
    }

    @Test void twoStoreInstancesCannotReserveTheSameRoomForDifferentRequests() throws Exception {
        var first = openStore();
        var second = openStore();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var attempt1 = workers.submit(() -> tryToReserve(first, "first-key", alice, ready, start));
            var attempt2 = workers.submit(() -> tryToReserve(second, "second-key", bob, ready, start));
            boolean bothReady = ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            assertTrue(bothReady);

            var result1 = attempt1.get(5, TimeUnit.SECONDS);
            var result2 = attempt2.get(5, TimeUnit.SECONDS);
            assertTrue((result1 == null) ^ (result2 == null));
            var winner = result1 == null ? result2 : result1;
            assertEquals(winner, openStore().reserve(winner.operationKey(), winner.code(), winner.creator()));
        }
    }

    @Test void aStorageFailureLeavesTheReservationPendingAndCanBeRetried() throws SQLException {
        var store = openStore();
        var pending = store.reserve("first-key", "ROOM01", alice);
        var match = new RecordedMatch(pending.code(), "GAME01", alice, null, Instant.EPOCH);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER fail_confirmation AFTER UPDATE OF game_id ON match_creations
                    BEGIN SELECT RAISE(ABORT, 'Confirmation failed'); END
                    """);
            var failure = assertThrows(IllegalStateException.class, () -> store.confirm("first-key", match));
            assertInstanceOf(SQLException.class, failure.getCause());
            assertEquals(pending, openStore().reserve("first-key", "ROOM01", alice));
            statement.executeUpdate("DROP TRIGGER fail_confirmation");
        }
        assertEquals("GAME01", openStore().confirm("first-key", match).gameId());
    }

    @Test void aFailedReleaseRollsBackTheRejectedKeyAndADuplicateRejectionCannotReleaseANewReservation() throws SQLException {
        var store = openStore();
        var pending = store.reserve("first-key", "ROOM01", alice);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER fail_release BEFORE DELETE ON match_creations
                    BEGIN SELECT RAISE(ABORT, 'Release failed'); END
                    """);
            assertThrows(IllegalStateException.class, () -> store.reject("first-key"));
            assertEquals(pending, openStore().reserve("first-key", "ROOM01", alice));
            statement.executeUpdate("DROP TRIGGER fail_release");
        }
        store.reject("first-key");
        var replacement = store.reserve("second-key", "ROOM01", bob);
        store.reject("first-key");
        assertEquals(replacement, openStore().reserve("second-key", "ROOM01", bob));
        assertThrows(CreationConflict.class, () -> openStore().reserve("first-key", "ROOM02", alice));
        var confirmed = store.confirm("second-key", new RecordedMatch("ROOM01", "GAME01", bob, null, Instant.EPOCH));
        assertThrows(IllegalStateException.class, () -> store.reject("second-key"));
        assertEquals(confirmed, openStore().reserve("second-key", "ROOM01", bob));
    }

    @Test void lateOrConflictingCatalogUpdatesPreserveTheRecordedOpponent() {
        openStore();
        var catalog = new SqliteMatchCatalog(databasePath());
        var confirmed = new RecordedMatch("ROOM01", "game-1", alice, bob, Instant.EPOCH);
        catalog.record(confirmed);
        catalog.record(new RecordedMatch("ROOM01", "game-1", alice, null, Instant.EPOCH));
        assertThrows(IllegalStateException.class, () -> catalog.record(
                new RecordedMatch("ROOM01", "game-1", alice, new User("other", "Other"), Instant.EPOCH)));
        assertEquals(confirmed, catalog.findByCode("ROOM01").orElseThrow());
    }

    private MatchCreation tryToReserve(SqliteMatchCreationStore store, String key, User creator, CountDownLatch ready,
                                       CountDownLatch start) throws InterruptedException {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try { return store.reserve(key, "ROOM01", creator); }
        catch (CreationConflict conflict) { return null; }
    }

    private Path databasePath() { return directory.resolve("matches.sqlite"); }

    private SqliteMatchCreationStore openStore() {
        var store = new SqliteMatchCreationStore(databasePath());
        store.initializeSchema();
        return store;
    }
}
