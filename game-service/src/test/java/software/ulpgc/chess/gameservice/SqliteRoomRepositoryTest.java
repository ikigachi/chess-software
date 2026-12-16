package software.ulpgc.chess.gameservice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.usecases.JoinRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.MoveUseCase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteRoomRepository;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class SqliteRoomRepositoryTest {
    @TempDir Path directory;

    @Test void reportsAPathThatSQLiteCannotOpen() throws Exception {
        Path database = Files.createDirectory(directory.resolve("rooms.sqlite"));

        var failure = assertThrows(IllegalStateException.class, () -> repository(database));

        assertEquals("Could not initialize room storage.", failure.getMessage());
        assertInstanceOf(SQLException.class, failure.getCause());
    }

    @Test void reloadsWaitingAndPlayedRoomsWithTheRecordedPromotion() {
        Path database = directory.resolve("chess/rooms.sqlite");
        var repository = repository(database);
        assertTrue(repository.findByCode("MISSING").isEmpty());
        User white = new User("white", "Zoë");
        User black = new User("black", "Renée");
        Room room = Room.create("GAME01", white);
        repository.save(room);
        assertEquals(room, repository(database).findByCode(room.code()).orElseThrow());

        room = room.join(black);
        List<String> moves = List.of("a2a4", "h7h5", "a4a5", "h5h4", "a5a6", "h4h3", "a6b7", "h3g2");
        for (int index = 0; index < moves.size(); index++) {
            String notation = moves.get(index);
            room = room.move(index % 2 == 0 ? white : black, move(notation, null));
        }
        room = room.move(white, move("b7a8", Promotion.Knight));
        repository.save(room);

        Room restored = repository(database).findByCode(room.code()).orElseThrow();
        assertEquals(room, restored);
        assertEquals(Piece.WhiteKnight, restored.game().pieceAt(Square.at("a8")));
    }

    @Test void continuesAnExistingGameWithoutChangingIdentifiersDatesOrAnotherRoomsHistory() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var rooms = connection.prepareStatement("""
                     INSERT INTO rooms (code, game_id, white_id, white_name, black_id, black_name, created_at)
                     VALUES (?, ?, 'white', 'Alice', 'black', 'Bob', '2026-11-17 12:00:00')
                     """);
             var moves = connection.prepareStatement("""
                     INSERT INTO moves (room_code, ply, origin, destination) VALUES (?, 1, ?, ?)
                     """)) {
            for (int index = 1; index <= 2; index++) {
                String code = "ROOM0" + index;
                rooms.setString(1, code);
                rooms.setString(2, "stored-game-" + index);
                rooms.executeUpdate();
                moves.setString(1, code);
                moves.setString(2, index == 1 ? "e2" : "d2");
                moves.setString(3, index == 1 ? "e4" : "d4");
                moves.executeUpdate();
            }
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("""
                        CREATE TRIGGER reject_room_updates BEFORE UPDATE ON rooms
                        BEGIN SELECT RAISE(ABORT, 'Moves must preserve room metadata'); END
                        """);
            }
        }

        Room first = repository.findByCode("ROOM01").orElseThrow();
        Room second = repository.findByCode("ROOM02").orElseThrow();
        assertEquals("stored-game-1", first.game().id());
        assertEquals("stored-game-2", second.game().id());
        assertEquals(List.of(move("e2e4", null)), first.game().moves());
        assertEquals(List.of(move("d2d4", null)), second.game().moves());
        var play = new MoveUseCase(repository);
        var expected = GameWithSeats.from(first);
        Game updated = play.execute(expected, first.black().id(), move("e7e5", null));
        assertThrows(MoveUseCase.PositionChanged.class,
                () -> play.execute(expected, first.black().id(), move("d7d5", null)));
        Room continued = new Room(first.code(), first.white(), first.black(), updated);

        var reopened = repository(database);
        assertEquals(continued, reopened.findByCode(first.code()).orElseThrow());
        assertEquals(GameWithSeats.from(continued), reopened.findByGameId(first.game().id()).orElseThrow());
        assertEquals(second, reopened.findByCode(second.code()).orElseThrow());
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var query = connection.prepareStatement("SELECT created_at FROM rooms ORDER BY code");
             var rows = query.executeQuery()) {
            for (int index = 0; index < 2; index++) {
                assertTrue(rows.next());
                assertEquals("2026-11-17 12:00:00", rows.getString("created_at"));
            }
            assertFalse(rows.next());
        }
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT id FROM games")) {
            assertFalse(rows.next());
        }
    }

    @Test void aNewCoordinatedGameStoresMovesAndSeatsByGameId() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        String code = "ROOM01";
        String gameId = "72c62e3d-ba94-4f85-945e-eba1f0a04611";
        Room initial = new CreateRoomOnceUseCase(repository).execute("creation-1", code, white, gameId);
        assertEquals(GameWithSeats.from(initial), repository.findByGameId(gameId).orElseThrow());
        Room ready = initial.join(black);
        repository.save(ready);
        Game updated = new MoveUseCase(repository).execute(GameWithSeats.from(ready), white.id(), move("e2e4", null));
        Room played = new Room(code, white, black, updated);
        var reopened = repository(database);
        assertEquals(GameWithSeats.from(played), reopened.findByGameId(gameId).orElseThrow());
        assertEquals(played, reopened.findByCode(code).orElseThrow());
        assertEquals(played, new CreateRoomOnceUseCase(reopened).execute("creation-1", code, white, gameId));

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("SELECT game_id, ply FROM game_moves")) {
                assertTrue(rows.next());
                assertEquals(gameId, rows.getString("game_id"));
                assertEquals(1, rows.getInt("ply"));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("SELECT room_code FROM moves")) {
                assertFalse(rows.next());
            }
            assertEquals(1, statement.executeUpdate("UPDATE rooms SET black_id = 'impostor' WHERE code = 'ROOM01'"));
        }

        assertEquals(GameWithSeats.from(played), reopened.findByGameId(gameId).orElseThrow());
        Room inconsistent = reopened.findByCode(code).orElseThrow();
        Game attempt = inconsistent.move(inconsistent.black(), move("e7e5", null)).game();
        assertFalse(reopened.saveGameIfCurrent(GameWithSeats.from(inconsistent), attempt));
        assertEquals(played.game(), reopened.findByGameId(gameId).orElseThrow().game());
    }

    @Test void previouslyRegisteredGamesCanStillReadTheirSeatsFromTheRoom() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        String gameId = "registered-game";
        Room played = new Room("ROOM01", white, black, Game.initial(gameId)).move(white, move("e2e4", null));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO games (id) VALUES ('registered-game');
                    INSERT INTO rooms (code, game_id, white_id, white_name, black_id, black_name)
                    VALUES ('ROOM01', 'registered-game', 'white', 'Alice', 'black', 'Bob');
                    INSERT INTO game_moves (game_id, ply, origin, destination) VALUES ('registered-game', 1, 'e2', 'e4');
                    """);
        }

        var expected = repository.findByGameId(gameId).orElseThrow();
        assertEquals(GameWithSeats.from(played), expected);
        Game updated = new MoveUseCase(repository).execute(expected, black.id(), move("e7e5", null));
        assertEquals(new GameWithSeats(updated, white.id(), black.id()),
                repository(database).findByGameId(gameId).orElseThrow());
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT game_id FROM game_seats")) {
            assertFalse(rows.next());
        }
    }

    @Test void savesANewTurnByGameIdWithoutDependingOnRoomMetadata() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        String gameId = "72c62e3d-ba94-4f85-945e-eba1f0a04611";
        Room stored = new Room("ROOM01", white, black, Game.initial(gameId));
        repository.save(stored);

        var expected = new GameWithSeats(Game.initial(gameId), white.id(), black.id());
        Game advanced = expected.move(white.id(), move("e2e4", null));
        assertTrue(repository.saveGameIfCurrent(expected, advanced));
        assertFalse(repository.saveGameIfCurrent(expected, expected.move(white.id(), move("d2d4", null))));

        var reopened = repository(database);
        assertEquals(advanced, reopened.findByGameId(gameId).orElseThrow().game());
        assertEquals(new Room(stored.code(), white, black, advanced), reopened.findByCode(stored.code()).orElseThrow());
    }

    @Test void simultaneousTurnsFromTwoRepositoriesKeepOnlyTheFirstSavedMove() throws Exception {
        Path path = directory.resolve("rooms.sqlite");
        var firstRepository = repository(path);
        var secondRepository = new SqliteRoomRepository(new SqliteDatabase(path));
        User white = new User("white", "Alice");
        Room room = Room.create("ROOM01", white).join(new User("black", "Bob"));
        firstRepository.save(room);
        var expected = GameWithSeats.from(room);
        Game firstMove = expected.move(white.id(), move("e2e4", null));
        Game secondMove = expected.move(white.id(), move("d2d4", null));

        try (var workers = Executors.newFixedThreadPool(2);
             var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var transaction = connection.createStatement()) {
            transaction.executeUpdate("BEGIN IMMEDIATE");
            var started = new CountDownLatch(2);
            var firstWrite = workers.submit(() -> {
                started.countDown();
                return firstRepository.saveGameIfCurrent(expected, firstMove);
            });
            var secondWrite = workers.submit(() -> {
                started.countDown();
                return secondRepository.saveGameIfCurrent(expected, secondMove);
            });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> firstWrite.get(250, TimeUnit.MILLISECONDS));
                assertThrows(TimeoutException.class, () -> secondWrite.get(250, TimeUnit.MILLISECONDS));
            } finally {
                transaction.executeUpdate("ROLLBACK");
            }

            boolean firstSaved = firstWrite.get(5, TimeUnit.SECONDS);
            assertNotEquals(firstSaved, secondWrite.get(5, TimeUnit.SECONDS));
            assertEquals(firstSaved ? firstMove : secondMove, secondRepository.findByGameId(room.game().id()).orElseThrow().game());
        }
    }

    @Test void joiningPreservesStoredMovesAndRollsBackBothSeatWritesOnFailure() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        Game recorded = Game.initial("game-1").move(move("e2e4", null));
        Room waiting = new Room("ROOM01", white, null, recorded);
        repository.save(waiting);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_history_rewrite BEFORE DELETE ON game_moves
                    BEGIN SELECT RAISE(ABORT, 'The join must preserve existing move rows'); END
                    """);
            statement.executeUpdate("""
                    CREATE TRIGGER reject_black_assignment BEFORE UPDATE OF black_id ON game_seats
                    WHEN NEW.black_id = 'rejected'
                    BEGIN SELECT RAISE(ABORT, 'Test assignment failure'); END
                    """);
        }

        var join = new JoinRoomUseCase(repository, repository);
        assertThrows(IllegalStateException.class, () -> join.execute(waiting.code(), new User("rejected", "Rejected")));
        assertEquals(waiting, repository.findByCode(waiting.code()).orElseThrow());
        Room joined = join.execute(waiting.code(), black);
        assertEquals(GameWithSeats.from(joined), repository.findByGameId(recorded.id()).orElseThrow());
        assertFalse(repository.assignBlackSeat(waiting.join(new User("other", "Other"))));
        assertEquals(joined, repository(database).findByCode(waiting.code()).orElseThrow());
        assertEquals(recorded, joined.game());
    }

    @Test void aFailedGameHistoryWritePreservesThePreviouslySavedPosition() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        Room saved = Room.create("GAME01", white).join(black).move(white, move("e2e4", null));
        repository.save(saved);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_third_move BEFORE INSERT ON game_moves WHEN NEW.ply = 3
                    BEGIN SELECT RAISE(ABORT, 'Test write failure'); END
                    """);
        }
        Game advanced = saved.move(black, move("e7e5", null)).move(white, move("g1f3", null)).game();

        assertThrows(IllegalStateException.class, () -> repository.saveGameIfCurrent(GameWithSeats.from(saved), advanced));
        assertEquals(saved, repository(database).findByCode(saved.code()).orElseThrow());
    }

    @Test void aFailedSavePreservesBothPlayersAndTheExistingHistory() throws Exception {
        Path database = directory.resolve("rooms.sqlite");
        var repository = repository(database);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        Room saved = Room.create("GAME01", white).join(black).move(white, move("e2e4", null));
        repository.save(saved);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_second_move BEFORE INSERT ON game_moves WHEN NEW.ply = 2
                    BEGIN SELECT RAISE(ABORT, 'Test write failure'); END
                    """);
        }
        Room changed = new Room(saved.code(), new User("replacement", "Renamed"), black,
                saved.move(black, move("e7e5", null)).game());

        assertThrows(IllegalStateException.class, () -> repository.save(changed));
        assertEquals(saved, repository(database).findByCode(saved.code()).orElseThrow());
        assertEquals(GameWithSeats.from(saved), repository.findByGameId(saved.game().id()).orElseThrow());
    }

    @Test void rejectsGapsAndMissingFirstMovesWithoutChangingStoredHistory() throws Exception {
        Path path = directory.resolve("rooms.sqlite");
        var repository = repository(path);
        User white = new User("white", "Alice");
        User black = new User("black", "Bob");
        for (int ply : List.of(1, 2)) {
            Room room = Room.create("GAME0" + ply, white).join(black)
                    .move(white, move("e2e4", null)).move(black, move("e7e5", null));
            repository.save(room);
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                 var statement = connection.prepareStatement("UPDATE game_moves SET ply = 3 WHERE game_id = ? AND ply = ?")) {
                statement.setString(1, room.game().id());
                statement.setInt(2, ply);
                assertEquals(1, statement.executeUpdate());
            }

            var failure = assertThrows(IllegalStateException.class, () -> repository.findByCode(room.code()));
            assertEquals("Could not load the room.", failure.getMessage());
            assertInstanceOf(SQLException.class, failure.getCause());

            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                 var statement = connection.prepareStatement("UPDATE game_moves SET ply = ? WHERE game_id = ? AND ply = 3")) {
                statement.setInt(1, ply);
                statement.setString(2, room.game().id());
                assertEquals(1, statement.executeUpdate());
            }
            assertEquals(room, repository.findByCode(room.code()).orElseThrow());
        }
    }

    private SqliteRoomRepository repository(Path path) {
        SqliteDatabase database = new SqliteDatabase(path);
        database.initialize();
        return new SqliteRoomRepository(database);
    }

    private Move move(String notation, Promotion promotion) {
        return new Move(Square.at(notation.substring(0, 2)), Square.at(notation.substring(2)), promotion);
    }
}
