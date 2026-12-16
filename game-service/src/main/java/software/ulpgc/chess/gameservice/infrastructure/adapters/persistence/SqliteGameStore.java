package software.ulpgc.chess.gameservice.infrastructure.adapters.persistence;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Promotion;
import software.ulpgc.chess.application.domain.model.Square;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

final class SqliteGameStore {
    static String roomCodeClaim(String code) {
        return code == null ? null : UUID.nameUUIDFromBytes(code.getBytes(StandardCharsets.UTF_8)).toString();
    }

    boolean hasRoomCodeClaim(Connection connection, String code) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM game_room_code_claims WHERE code_claim = ?")) {
            query.setString(1, roomCodeClaim(code));
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    void registerGame(Connection connection, String gameId, String whiteId, String blackId) throws SQLException {
        try (var insert = connection.prepareStatement("INSERT INTO games (id) VALUES (?)")) {
            insert.setString(1, gameId);
            insert.executeUpdate();
        }
        writeSeats(connection, gameId, whiteId, blackId,
                "INSERT INTO game_seats (white_id, black_id, game_id) VALUES (?, ?, ?)");
    }

    void updateSeats(Connection connection, String gameId, String whiteId, String blackId) throws SQLException {
        writeSeats(connection, gameId, whiteId, blackId,
                "UPDATE game_seats SET white_id = ?, black_id = ? WHERE game_id = ?");
    }

    private void writeSeats(Connection connection, String gameId, String whiteId, String blackId, String sql)
            throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, whiteId);
            statement.setString(2, blackId);
            statement.setString(3, gameId);
            statement.executeUpdate();
        }
    }

    void assignBlackSeat(Connection connection, String gameId, String whiteId, String blackId) throws SQLException {
        if (!tryAssignBlackSeat(connection, gameId, whiteId, blackId, true) && findSeats(connection, gameId).isPresent())
            throw new SQLException("The game seats do not match the stored room.");
    }

    boolean tryAssignBlackSeat(Connection connection, String gameId, String whiteId, String blackId, boolean allowRoomGame)
            throws SQLException {
        try (var update = connection.prepareStatement("""
                UPDATE game_seats SET black_id = ? WHERE game_id = ? AND white_id = ? AND white_id <> ? AND black_id IS NULL
                AND (? OR EXISTS (SELECT 1 FROM game_creations WHERE game_creations.game_id = game_seats.game_id))
                """)) {
            update.setString(1, blackId);
            update.setString(2, gameId);
            update.setString(3, whiteId);
            update.setString(4, blackId);
            update.setBoolean(5, allowRoomGame);
            return update.executeUpdate() == 1;
        }
    }

    Optional<GameSeats> findSeats(Connection connection, String gameId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT white_id, black_id FROM game_seats WHERE game_id = ?")) {
            query.setString(1, gameId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new GameSeats(rows.getString("white_id"), rows.getString("black_id")));
            }
        }
    }

    Game readGame(Connection connection, String roomCode, String gameId) throws SQLException {
        return readStoredGame(connection, gameId, historyKey(connection, roomCode, gameId));
    }

    Game readGameById(Connection connection, String gameId) throws SQLException {
        return readStoredGame(connection, gameId, new HistoryKey("game_moves", "game_id", gameId));
    }

    private Game readStoredGame(Connection connection, String gameId, HistoryKey history) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT ply, origin, destination, promotion FROM %s
                WHERE %s = ? ORDER BY ply
                """.formatted(history.table(), history.column()))) {
            query.setString(1, history.value());
            try (ResultSet rows = query.executeQuery()) {
                return Game.replay(gameId, readMoves(rows));
            }
        }
    }

    private List<Move> readMoves(ResultSet rows) throws SQLException {
        List<Move> moves = new ArrayList<>();
        while (rows.next()) {
            if (rows.getInt("ply") != moves.size() + 1)
                throw new SQLException("Stored move history must start at 1 and have no gaps.");
            String promotion = rows.getString("promotion");
            moves.add(new Move(Square.at(rows.getString("origin")), Square.at(rows.getString("destination")),
                    promotion == null ? null : Promotion.valueOf(promotion)));
        }
        return moves;
    }

    void saveMoves(Connection connection, String roomCode, Game game) throws SQLException {
        writeMoves(connection, historyKey(connection, roomCode, game.id()), game.moves());
    }

    void saveMovesById(Connection connection, Game game) throws SQLException {
        writeMoves(connection, new HistoryKey("game_moves", "game_id", game.id()), game.moves());
    }

    private void writeMoves(Connection connection, HistoryKey history, List<Move> moves) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM %s WHERE %s = ?"
                     .formatted(history.table(), history.column()));
             PreparedStatement insert = connection.prepareStatement("""
                     INSERT INTO %s (%s, ply, origin, destination, promotion) VALUES (?, ?, ?, ?, ?)
                     """.formatted(history.table(), history.column()))) {
            delete.setString(1, history.value());
            delete.executeUpdate();
            for (int index = 0; index < moves.size(); index++) {
                Move move = moves.get(index);
                insert.setString(1, history.value());
                insert.setInt(2, index + 1);
                insert.setString(3, move.from().coordinate());
                insert.setString(4, move.to().coordinate());
                insert.setString(5, move.promotion() == null ? null : move.promotion().name());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private HistoryKey historyKey(Connection connection, String roomCode, String gameId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM games WHERE id = ?")) {
            query.setString(1, gameId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new HistoryKey("game_moves", "game_id", gameId)
                        : new HistoryKey("moves", "room_code", roomCode);
            }
        }
    }

    private record HistoryKey(String table, String column, String value) {}

    record GameSeats(String whiteId, String blackId) {
        boolean matches(GameWithSeats expected) {
            return expected.whiteId().equals(whiteId) && Objects.equals(blackId, expected.blackId());
        }
    }
}
