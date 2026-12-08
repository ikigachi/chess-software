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
        assertNotNull(pending.requestedGameId());

        var reopened = openStore();
        assertEquals(pending, reopened.reserve("first-key", "ROOM01", alice));
        assertThrows(CreationConflict.class, () -> reopened.confirm("first-key",
                new RecordedMatch(pending.code(), "unexpected-game", alice, null, Instant.EPOCH)));
        assertEquals(pending, reopened.reserve("first-key", "ROOM01", alice));
        var match = new RecordedMatch(pending.code(), pending.requestedGameId().toString(), alice, null, Instant.EPOCH);
        MatchCreation confirmed = reopened.confirm("first-key", match);
        assertTrue(confirmed.isConfirmed());
        assertEquals(pending.requestedGameId().toString(), confirmed.gameId());

        var afterConfirmation = openStore();
        assertEquals(confirmed, afterConfirmation.confirm(pending.operationKey(), match));
        assertEquals(confirmed, afterConfirmation.reserve("first-key", "ROOM01", alice));
    }

    @Test void initializesAnExistingDatabaseWithAPendingRequestThatHasNoRequestedGameId() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE match_creations (
                        operation_key TEXT NOT NULL PRIMARY KEY, code TEXT NOT NULL UNIQUE,
                        creator_id TEXT NOT NULL, creator_name TEXT NOT NULL, game_id TEXT UNIQUE
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO match_creations VALUES ('old-key', 'OLD01', 'alice', 'Recorded Alice', NULL)
                    """);
        }

        var store = openStore();
        var pending = store.reserve("old-key", "OLD01", alice);
        assertFalse(pending.isConfirmed());
        assertNull(pending.requestedGameId());
        assertEquals("OLD01", store.confirm("old-key", new RecordedMatch("OLD01", "OLD01", alice, null, Instant.EPOCH)).gameId());
        assertNotNull(openStore().reserve("new-key", "NEW01", alice).requestedGameId());
    }

    @Test void conflictsCannotReplaceTheRequestOrReuseAConfirmedGame() {
        var store = openStore();
        var first = store.reserve("first-key", "ROOM01", alice);
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM02", alice));
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM01", bob));
        assertThrows(CreationConflict.class, () -> store.reserve("first-key", "ROOM01", new User(alice.id(), "Changed name")));
        assertThrows(CreationConflict.class, () -> store.reserve("other-key", "ROOM01", alice));
        var aliceMatch = new RecordedMatch("ROOM01", first.requestedGameId().toString(), alice, null, Instant.EPOCH);
        assertThrows(CreationConflict.class, () -> store.confirm("unknown-key", aliceMatch));
        assertEquals(first, store.reserve("first-key", "ROOM01", alice));

        var confirmed = store.confirm("first-key", aliceMatch);
        var second = store.reserve("other-key", "ROOM02", bob);
        var bobMatch = new RecordedMatch("ROOM02", second.requestedGameId().toString(), bob, null, Instant.EPOCH);
        assertThrows(CreationConflict.class, () -> store.confirm("first-key",
                new RecordedMatch("ROOM01", bobMatch.gameId(), alice, null, Instant.EPOCH)));
        assertThrows(CreationConflict.class, () -> store.confirm("other-key",
                new RecordedMatch("ROOM02", aliceMatch.gameId(), bob, null, Instant.EPOCH)));
        assertThrows(CreationConflict.class, () -> store.confirm("other-key",
                new RecordedMatch("ROOM01", bobMatch.gameId(), bob, null, Instant.EPOCH)));
        assertEquals(second, store.reserve("other-key", "ROOM02", bob));
        assertEquals(confirmed, store.reserve("first-key", "ROOM01", alice));
        assertEquals(bobMatch.gameId(), store.confirm("other-key", bobMatch).gameId());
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
        var match = new RecordedMatch(pending.code(), pending.requestedGameId().toString(), alice, null, Instant.EPOCH);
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
        assertEquals(match.gameId(), openStore().confirm("first-key", match).gameId());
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
        var confirmed = store.confirm("second-key",
                new RecordedMatch("ROOM01", replacement.requestedGameId().toString(), bob, null, Instant.EPOCH));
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
