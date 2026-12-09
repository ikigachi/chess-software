package software.ulpgc.chess.gameservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.gameservice.application.domain.model.GameCreation;
import software.ulpgc.chess.gameservice.application.ports.GameCreationStore;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

public final class SqliteGameCreationStore implements GameCreationStore {
    private final SqliteDatabase database;
    private final SqliteGameStore games = new SqliteGameStore();

    public SqliteGameCreationStore(SqliteDatabase database) {
        this.database = Objects.requireNonNull(database);
    }

    @Override public GameWithSeats createOnce(GameCreation creation) {
        Objects.requireNonNull(creation);
        try (var connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                var game = createOrReadGame(connection, creation);
                connection.commit();
                return game;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (Conflict conflict) {
            throw conflict;
        } catch (SQLException | IllegalArgumentException failure) {
            throw new IllegalStateException("Could not register the game.", failure);
        }
    }

    private GameWithSeats createOrReadGame(Connection connection, GameCreation creation) throws SQLException {
        String gameId = creation.gameId();
        if (reserveCreation(connection, creation)) {
            games.registerGame(connection, gameId, creation.whiteId(), null);
            return new GameWithSeats(Game.initial(gameId), creation.whiteId(), null);
        }
        requireSameCreation(connection, creation);
        var seats = games.findSeats(connection, gameId)
                .orElseThrow(() -> new SQLException("The created game has no stored seats."));
        if (!creation.whiteId().equals(seats.whiteId()))
            throw new SQLException("The stored White player does not match the game creation.");
        return new GameWithSeats(games.readGameById(connection, gameId), seats.whiteId(), seats.blackId());
    }

    private boolean reserveCreation(Connection connection, GameCreation creation) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO game_creations (operation_key, game_id, white_id)
                SELECT ?, ?, ?
                WHERE NOT EXISTS (SELECT 1 FROM games WHERE id = ?)
                  AND NOT EXISTS (SELECT 1 FROM rooms WHERE game_id = ?)
                ON CONFLICT DO NOTHING
                """)) {
            insert.setString(1, creation.operationKey());
            insert.setString(2, creation.gameId());
            insert.setString(3, creation.whiteId());
            insert.setString(4, creation.gameId());
            insert.setString(5, creation.gameId());
            return insert.executeUpdate() == 1;
        }
    }

    private void requireSameCreation(Connection connection, GameCreation creation) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT game_id, white_id FROM game_creations WHERE operation_key = ?
                """)) {
            query.setString(1, creation.operationKey());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new Conflict("The game identifier is already in use.");
                if (!creation.gameId().equals(rows.getString("game_id"))
                        || !creation.whiteId().equals(rows.getString("white_id")))
                    throw new Conflict("Creation key was already used for a different request.");
            }
        }
    }
}
