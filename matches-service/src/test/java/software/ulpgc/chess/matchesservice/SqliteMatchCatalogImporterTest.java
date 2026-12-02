package software.ulpgc.chess.matchesservice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.Square;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.infrastructure.adapters.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.SqliteRoomRepository;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCatalog;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCatalogImporter;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCreationStore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SqliteMatchCatalogImporterTest {
    @TempDir Path directory;
    private Path snapshot;
    private Path matchesDatabase;
    private SqliteDatabase roomsDatabase;
    private SqliteRoomRepository rooms;
    private final SqliteMatchCatalogImporter importer = new SqliteMatchCatalogImporter();
    private final User white = new User("white-id", "Recorded Alicia");
    private final User black = new User("black-id", "Recorded Bruno");

    @BeforeEach void initializeRoomSnapshot() {
        snapshot = directory.resolve("room backup #1.sqlite");
        matchesDatabase = directory.resolve("matches.sqlite");
        roomsDatabase = new SqliteDatabase(snapshot);
        roomsDatabase.initialize();
        rooms = new SqliteRoomRepository(roomsDatabase);
    }

    @Test void commandImportsPlayedAndWaitingRoomsWithoutChangingTheSnapshotOrExistingReservations() throws Exception {
        Room played = new Room("PLAYED", white, black, Game.initial("game-with-a-different-id"))
                .move(white, new Move(Square.at("e2"), Square.at("e4")));
        rooms.save(played);
        rooms.save(Room.create("WAITING", white));
        try (var connection = roomsDatabase.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE rooms SET created_at = '2026-01-02 03:04:05' WHERE code = 'PLAYED'");
        }
        byte[] sourceBeforeImport = Files.readAllBytes(snapshot);
        var creations = new SqliteMatchCreationStore(matchesDatabase);
        creations.initializeSchema();
        var reserved = creations.reserve("existing-operation", "OTHER", white);

        Main.main(new String[]{"--import-rooms", snapshot.toString(), matchesDatabase.toString()});
        assertEquals(0, importer.importRooms(snapshot, matchesDatabase));
        assertEquals(reserved, creations.reserve("existing-operation", "OTHER", white));
        assertArrayEquals(sourceBeforeImport, Files.readAllBytes(snapshot));
        assertEquals(played, rooms.findByCode("PLAYED").orElseThrow());
        try (var target = DriverManager.getConnection("jdbc:sqlite:" + matchesDatabase);
             var statement = target.createStatement();
             var catalog = statement.executeQuery("SELECT * FROM match_catalog ORDER BY code")) {
            assertTrue(catalog.next());
            assertEquals("PLAYED", catalog.getString("code"));
            assertEquals(played.game().id(), catalog.getString("game_id"));
            assertEquals(white.id(), catalog.getString("white_id"));
            assertEquals(white.name(), catalog.getString("white_name"));
            assertEquals(black.id(), catalog.getString("black_id"));
            assertEquals(black.name(), catalog.getString("black_name"));
            assertEquals("2026-01-02 03:04:05", catalog.getString("created_at"));
            assertTrue(catalog.next());
            assertEquals("WAITING", catalog.getString("code"));
            assertNull(catalog.getString("black_id"));
            assertNull(catalog.getString("black_name"));
            assertFalse(catalog.next());
        }
        try (var target = DriverManager.getConnection("jdbc:sqlite:" + matchesDatabase);
             var statement = target.createStatement();
             var tables = statement.executeQuery("SELECT name FROM sqlite_schema WHERE name IN ('moves', 'rooms')")) {
            assertFalse(tables.next());
        }
    }

    @Test void aConflictingRecordRollsBackTheWholeImport() throws SQLException {
        Room waiting = Room.create("EXISTING", white);
        rooms.save(waiting);
        assertEquals(1, importer.importRooms(snapshot, matchesDatabase));
        rooms.save(waiting.join(black));
        rooms.save(Room.create("NEW", white));

        var conflict = assertThrows(IllegalStateException.class, () -> importer.importRooms(snapshot, matchesDatabase));
        assertTrue(conflict.getMessage().contains("EXISTING"));
        try (var target = DriverManager.getConnection("jdbc:sqlite:" + matchesDatabase);
             var statement = target.createStatement();
             var catalog = statement.executeQuery("SELECT code, black_id FROM match_catalog")) {
            assertTrue(catalog.next());
            assertEquals("EXISTING", catalog.getString("code"));
            assertNull(catalog.getString("black_id"));
            assertFalse(catalog.next());
        }
    }

    @Test void rejectsAMissingSnapshotAndRefusesToUseTheSameFileAsTheTarget() throws Exception {
        byte[] original = Files.readAllBytes(snapshot);
        assertThrows(IllegalArgumentException.class, () -> importer.importRooms(directory.resolve("missing.sqlite"), matchesDatabase));
        assertFalse(Files.exists(matchesDatabase));
        assertThrows(IllegalArgumentException.class, () -> importer.importRooms(snapshot, snapshot));
        assertArrayEquals(original, Files.readAllBytes(snapshot));
    }

    @Test void lateOrConflictingEntryResponsesCannotOverwriteTheRecordedBlackParticipant() throws SQLException {
        new SqliteMatchCreationStore(matchesDatabase).initializeSchema();
        var catalog = new SqliteMatchCatalog(matchesDatabase);
        var createdAt = Instant.parse("2026-01-02T03:04:05Z");
        catalog.record(new RecordedMatch("ROOM01", "game-1", white, black, createdAt));
        catalog.record(new RecordedMatch("ROOM01", "game-1", white, null, createdAt));
        assertThrows(IllegalStateException.class, () -> catalog.record(
                new RecordedMatch("ROOM01", "game-1", white, new User("other", "Other"), createdAt)));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + matchesDatabase);
             var statement = connection.createStatement();
             var match = statement.executeQuery("SELECT black_id, black_name FROM match_catalog WHERE code = 'ROOM01'")) {
            assertTrue(match.next());
            assertEquals(black.id(), match.getString("black_id"));
            assertEquals(black.name(), match.getString("black_name"));
        }
    }
}
