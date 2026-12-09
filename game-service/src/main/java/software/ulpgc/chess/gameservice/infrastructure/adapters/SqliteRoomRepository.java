package software.ulpgc.chess.gameservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.ports.BlackSeatWriter;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.ports.GameById;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationStore;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationTime;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreation;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;

import java.sql.*;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;

public final class SqliteRoomRepository implements RoomRepository, RoomCreationStore, RoomCreationTime,
        GameById, GameHistoryWriter, BlackSeatWriter {
    private final SqliteDatabase database;
    private final SqliteGameHistory history;

    public SqliteRoomRepository(SqliteDatabase database) {
        this.database = Objects.requireNonNull(database);
        this.history = new SqliteGameHistory();
    }

    @Override public Instant createdAt(String code) {
        try (var connection = database.openConnection();
             var query = connection.prepareStatement("SELECT created_at FROM rooms WHERE code = ?")) {
            query.setString(1, code);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("Room not found: " + code);
                return LocalDateTime.parse(rows.getString("created_at").replace(' ', 'T')).toInstant(ZoneOffset.UTC);
            }
        } catch (SQLException | DateTimeException exception) {
            throw new IllegalStateException("Could not read the room creation time.", exception);
        }
    }

    @Override public Optional<Room> findByCode(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Room code cannot be empty");
        return read("Could not load the room.", connection -> readRoom(connection, code));
    }

    @Override public Optional<GameWithSeats> findByGameId(String gameId) {
        if (gameId == null || gameId.isBlank()) throw new IllegalArgumentException("Game identifier cannot be empty");
        return read("Could not load the game.", connection -> readGameWithSeats(connection, gameId));
    }

    private <T> Optional<T> read(String failureMessage, StoredRead<T> operation) {
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                Optional<T> result = operation.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | IllegalArgumentException exception) {
                rollback(connection, exception);
                throw exception;
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw new IllegalStateException(failureMessage, exception);
        }
    }

    private Optional<Room> readRoom(Connection connection, String code) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT game_id, white_id, white_name, black_id, black_name FROM rooms WHERE code = ?
                """)) {
            query.setString(1, code);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                String gameId = rows.getString("game_id");
                User white = new User(rows.getString("white_id"), rows.getString("white_name"));
                String blackId = rows.getString("black_id");
                User black = blackId == null ? null : new User(blackId, rows.getString("black_name"));
                return Optional.of(new Room(code, white, black, history.readGame(connection, code, gameId)));
            }
        }
    }

    private Optional<GameWithSeats> readGameWithSeats(Connection connection, String gameId) throws SQLException {
        var assignedSeats = readAssignedSeats(connection, gameId);
        if (assignedSeats.isPresent()) {
            GameSeats seats = assignedSeats.orElseThrow();
            return Optional.of(new GameWithSeats(history.readGameById(connection, gameId), seats.whiteId(), seats.blackId()));
        }
        return readLegacyGame(connection, gameId).map(LegacyGame::gameWithSeats);
    }

    private Optional<LegacyGame> readLegacyGame(Connection connection, String gameId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT rooms.code, rooms.white_id, rooms.black_id,
                       CASE WHEN games.id IS NULL THEN rooms.code END AS legacy_room_code
                FROM rooms LEFT JOIN games ON games.id = rooms.game_id
                WHERE rooms.game_id = ?
                """)) {
            query.setString(1, gameId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                String roomCode = rows.getString("code");
                String whiteId = rows.getString("white_id");
                String blackId = rows.getString("black_id");
                String legacyCode = rows.getString("legacy_room_code");
                if (rows.next()) throw new SQLException("More than one room matches the stored game identifier.");
                Game game = legacyCode == null ? history.readGameById(connection, gameId)
                        : history.readGame(connection, legacyCode, gameId);
                return Optional.of(new LegacyGame(roomCode, new GameWithSeats(game, whiteId, blackId)));
            }
        }
    }

    private Optional<GameSeats> readAssignedSeats(Connection connection, String gameId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT white_id, black_id FROM game_seats WHERE game_id = ?")) {
            query.setString(1, gameId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new GameSeats(rows.getString("white_id"), rows.getString("black_id")));
            }
        }
    }

    @Override public void save(Room room) {
        if (room == null) throw new IllegalArgumentException("Room cannot be null");
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                if (insertInitialRoom(connection, room)) registerGame(connection, room);
                else {
                    updateRoomParticipants(connection, room);
                    writeGameSeats(connection, room, "UPDATE game_seats SET white_id = ?, black_id = ? WHERE game_id = ?");
                }
                history.saveMoves(connection, room.code(), room.game());
                connection.commit();
            } catch (SQLException exception) {
                rollback(connection, exception);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not save the room.", exception);
        }
    }

    @Override public boolean assignBlackSeat(Room joinedRoom) {
        if (joinedRoom.black() == null) throw new IllegalArgumentException("A Black player is required.");
        try (var connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                boolean assigned = assignRoomBlackSeat(connection, joinedRoom);
                if (assigned) assignGameBlackSeat(connection, joinedRoom);
                connection.commit();
                return assigned;
            } catch (SQLException exception) {
                rollback(connection, exception);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not save the Black seat.", exception);
        }
    }

    private boolean assignRoomBlackSeat(Connection connection, Room room) throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE rooms SET black_id = ?, black_name = ?
                WHERE code = ? AND game_id = ? AND white_id = ? AND white_name = ? AND black_id IS NULL
                """)) {
            update.setString(1, room.black().id());
            update.setString(2, room.black().name());
            update.setString(3, room.code());
            update.setString(4, room.game().id());
            update.setString(5, room.white().id());
            update.setString(6, room.white().name());
            return update.executeUpdate() == 1;
        }
    }

    private void assignGameBlackSeat(Connection connection, Room room) throws SQLException {
        String gameId = room.game().id();
        try (var update = connection.prepareStatement("""
                UPDATE game_seats SET black_id = ? WHERE game_id = ? AND white_id = ? AND black_id IS NULL
                """)) {
            update.setString(1, room.black().id());
            update.setString(2, gameId);
            update.setString(3, room.white().id());
            if (update.executeUpdate() == 0 && readAssignedSeats(connection, gameId).isPresent())
                throw new SQLException("The game seats do not match the stored room.");
        }
    }

    @Override public boolean saveGameIfCurrent(GameWithSeats expected, Game updated) {
        if (!expected.game().id().equals(updated.id())) throw new IllegalArgumentException("The game identifier cannot change.");
        try (var connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                boolean current = saveCurrentGame(connection, expected, updated);
                connection.commit();
                return current;
            } catch (SQLException | IllegalArgumentException exception) {
                rollback(connection, exception);
                throw exception;
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not save the game history.", exception);
        }
    }

    private boolean saveCurrentGame(Connection connection, GameWithSeats expected, Game updated) throws SQLException {
        String gameId = updated.id();
        var seats = readAssignedSeats(connection, gameId);
        if (seats.isEmpty()) {
            var stored = readLegacyGame(connection, gameId).filter(game -> expected.equals(game.gameWithSeats()));
            if (stored.isEmpty()) return false;
            history.saveMoves(connection, stored.orElseThrow().roomCode(), updated);
            return true;
        }

        if (!seats.orElseThrow().equals(new GameSeats(expected.whiteId(), expected.blackId()))
                || !history.readGameById(connection, gameId).equals(expected.game())) return false;
        history.saveMovesById(connection, updated);
        return true;
    }

    @Override public Room createOnce(RoomCreation creation) {
        if (creation == null) throw new IllegalArgumentException("Room creation cannot be null.");
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                boolean inserted = insertInitialRoom(connection, creation.room());
                var previous = readCreation(connection, creation.operationKey());
                Room result;
                if (previous.isPresent()) {
                    if (!previous.orElseThrow().equals(creation))
                        throw new RoomCreationConflictException("Creation key was already used for a different request.");
                    result = readCreatedRoom(connection, creation);
                } else {
                    if (!inserted) throw new RoomCreationConflictException("The room code or game identifier is already in use.");
                    registerGame(connection, creation.room());
                    saveCreation(connection, creation);
                    result = creation.room();
                }
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not create the room.", exception);
        }
    }

    private void registerGame(Connection connection, Room room) throws SQLException {
        history.registerGame(connection, room.game().id());
        writeGameSeats(connection, room, "INSERT INTO game_seats (white_id, black_id, game_id) VALUES (?, ?, ?)");
    }

    private void writeGameSeats(Connection connection, Room room, String sql) throws SQLException {
        GameSeats seats = GameSeats.from(room);
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, seats.whiteId());
            statement.setString(2, seats.blackId());
            statement.setString(3, room.game().id());
            statement.executeUpdate();
        }
    }

    private boolean insertInitialRoom(Connection connection, Room room) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO rooms (code, game_id, white_id, white_name, black_id, black_name)
                SELECT ?, ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM rooms WHERE game_id = ?)
                ON CONFLICT(code) DO NOTHING
                """)) {
            bindRoom(insert, room);
            insert.setString(7, room.game().id());
            return insert.executeUpdate() == 1;
        }
    }

    private Room readCreatedRoom(Connection connection, RoomCreation creation) throws SQLException {
        try {
            Room stored = readRoom(connection, creation.room().code())
                    .orElseThrow(() -> new SQLException("The created room is missing."));
            creation.validateStoredRoom(stored);
            return stored;
        } catch (IllegalArgumentException exception) {
            throw new SQLException("Stored room is invalid.", exception);
        }
    }

    private Optional<RoomCreation> readCreation(Connection connection, String operationKey) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT room_code, game_id, creator_id, creator_name FROM room_creations WHERE operation_key = ?")) {
            query.setString(1, operationKey);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                var creator = new User(rows.getString("creator_id"), rows.getString("creator_name"));
                var room = new Room(rows.getString("room_code"), creator, null, Game.initial(rows.getString("game_id")));
                return Optional.of(new RoomCreation(operationKey, room));
            }
        } catch (IllegalArgumentException exception) {
            throw new SQLException("Stored room creation is invalid.", exception);
        }
    }

    private void saveCreation(Connection connection, RoomCreation creation) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO room_creations (operation_key, room_code, game_id, creator_id, creator_name) VALUES (?, ?, ?, ?, ?)
                """)) {
            insert.setString(1, creation.operationKey());
            insert.setString(2, creation.room().code());
            insert.setString(3, creation.room().game().id());
            insert.setString(4, creation.room().white().id());
            insert.setString(5, creation.room().white().name());
            insert.executeUpdate();
        }
    }

    private void updateRoomParticipants(Connection connection, Room room) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE rooms SET white_id = ?, white_name = ?, black_id = ?, black_name = ?
                WHERE code = ? AND game_id = ?
                """)) {
            bindParticipants(statement, room, 1);
            statement.setString(5, room.code());
            statement.setString(6, room.game().id());
            if (statement.executeUpdate() != 1)
                throw new SQLException("The room code or game identifier does not match the stored room.");
        }
    }

    private void bindRoom(PreparedStatement statement, Room room) throws SQLException {
        statement.setString(1, room.code());
        statement.setString(2, room.game().id());
        bindParticipants(statement, room, 3);
    }

    private void bindParticipants(PreparedStatement statement, Room room, int firstParameter) throws SQLException {
        User black = room.black();
        statement.setString(firstParameter, room.white().id());
        statement.setString(firstParameter + 1, room.white().name());
        statement.setString(firstParameter + 2, black == null ? null : black.id());
        statement.setString(firstParameter + 3, black == null ? null : black.name());
    }

    private void rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    @FunctionalInterface
    private interface StoredRead<T> {
        Optional<T> execute(Connection connection) throws SQLException;
    }

    private record GameSeats(String whiteId, String blackId) {
        static GameSeats from(Room room) {
            return new GameSeats(room.white().id(), room.black() == null ? null : room.black().id());
        }
    }

    private record LegacyGame(String roomCode, GameWithSeats gameWithSeats) {}
}
