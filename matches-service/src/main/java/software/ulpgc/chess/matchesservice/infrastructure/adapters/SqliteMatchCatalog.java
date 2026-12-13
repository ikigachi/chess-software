package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.MatchCatalog;
import software.ulpgc.chess.matchesservice.application.ports.MatchCatalogReader;
import software.ulpgc.chess.matchesservice.application.ports.PlayerMatchReader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SqliteMatchCatalog implements MatchCatalog, MatchCatalogReader, PlayerMatchReader {
    private static final DateTimeFormatter SQLITE_TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC);
    private final String url;

    public SqliteMatchCatalog(Path matchesDatabase) {
        url = "jdbc:sqlite:" + matchesDatabase.toAbsolutePath().normalize();
    }

    static void initializeSchema(Connection connection) throws IOException, SQLException {
        try (var schema = SqliteMatchCatalog.class.getResourceAsStream("/match-catalog-schema.sql");
             var statement = connection.createStatement()) {
            if (schema == null) throw new IOException("Missing database schema resource: match-catalog-schema.sql");
            statement.executeUpdate(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Override public Optional<RecordedMatch> findByCode(String code) {
        try (var connection = DriverManager.getConnection(url)) {
            return findByCode(connection, code);
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not read the match catalog.", exception);
        }
    }

    private Optional<RecordedMatch> findByCode(Connection connection, String code) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT code, game_id, white_id, white_name, black_id, black_name, created_at
                FROM match_catalog WHERE code = ?
                """)) {
            statement.setString(1, code);
            try (var row = statement.executeQuery()) {
                if (!row.next()) return Optional.empty();
                return Optional.of(readMatch(row));
            }
        } catch (DateTimeException | IllegalArgumentException exception) {
            throw new SQLException("The stored match is invalid.", exception);
        }
    }

    @Override public Optional<EntryReservation> reserveEntry(String code, User player) {
        return write(connection -> {
            try (var insert = connection.prepareStatement("""
                    INSERT INTO match_black_reservations (code, player_id, player_name)
                    SELECT code, ?, ? FROM match_catalog WHERE code = ? AND black_id IS NULL AND white_id <> ?
                    ON CONFLICT(code) DO NOTHING
                    """)) {
                insert.setString(1, player.id());
                insert.setString(2, player.name());
                insert.setString(3, code);
                insert.setString(4, player.id());
                insert.executeUpdate();
            }
            var stored = findByCode(connection, code);
            if (stored.isEmpty()) {
                if (isCreatingMatch(connection, code))
                    throw new IllegalStateException("The match creation is still pending.");
                return Optional.empty();
            }
            var match = stored.orElseThrow();
            boolean usesGameUuid = hasStandaloneGame(connection, match.gameId());
            if (match.white().id().equals(player.id()))
                return Optional.of(new EntryReservation(match, match.white(), usesGameUuid));
            if (match.hasPlayer(player))
                return Optional.of(new EntryReservation(match, match.black(), usesGameUuid));
            if (match.black() != null) throw new IllegalArgumentException("Room is full");
            User reserved = reservedBlackPlayer(connection, code);
            if (!reserved.id().equals(player.id())) throw new IllegalArgumentException("Room is full");
            return Optional.of(new EntryReservation(match, reserved, usesGameUuid));
        });
    }

    private boolean hasStandaloneGame(Connection connection, String gameId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM match_creations WHERE game_id = ? AND reserved_at IS NOT NULL")) {
            query.setString(1, gameId);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private boolean isCreatingMatch(Connection connection, String code) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM match_creations WHERE code = ? AND game_id IS NULL")) {
            query.setString(1, code);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private User reservedBlackPlayer(Connection connection, String code) throws SQLException {
        try (var query = connection.prepareStatement("SELECT player_id, player_name FROM match_black_reservations WHERE code = ?")) {
            query.setString(1, code);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("The Black reservation is missing.");
                return new User(rows.getString("player_id"), rows.getString("player_name"));
            }
        }
    }

    @Override public void releaseEntry(String code, User player) {
        try (var connection = DriverManager.getConnection(url)) {
            deleteReservation(connection, code, player.id());
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not release the Black reservation.", exception);
        }
    }

    @Override public List<RecordedMatch> findByPlayerId(String playerId) {
        try (var connection = DriverManager.getConnection(url);
             var statement = connection.prepareStatement("""
                     SELECT code, game_id, white_id, white_name, black_id, black_name, created_at
                     FROM match_catalog
                     WHERE white_id = ? OR black_id = ?
                     ORDER BY created_at DESC, code
                     """)) {
            statement.setString(1, playerId);
            statement.setString(2, playerId);
            var matches = new ArrayList<RecordedMatch>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) matches.add(readMatch(rows));
            }
            return List.copyOf(matches);
        } catch (SQLException | DateTimeException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not read the player's recorded matches.", exception);
        }
    }

    private RecordedMatch readMatch(ResultSet row) throws SQLException {
        var white = new User(row.getString("white_id"), row.getString("white_name"));
        String blackId = row.getString("black_id");
        User black = blackId == null ? null : new User(blackId, row.getString("black_name"));
        var createdAt = Instant.from(SQLITE_TIMESTAMP.parse(row.getString("created_at")));
        return new RecordedMatch(row.getString("code"), row.getString("game_id"), white, black, createdAt);
    }

    @Override public void record(RecordedMatch match) {
        write(connection -> {
            record(connection, match);
            return null;
        });
    }

    static void record(Connection connection, RecordedMatch match) throws SQLException {
        try (var statement = connection.prepareStatement("""
                     INSERT INTO match_catalog (code, game_id, white_id, white_name, black_id, black_name, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?)
                     ON CONFLICT(code) DO UPDATE SET
                         black_id = COALESCE(match_catalog.black_id, excluded.black_id),
                         black_name = COALESCE(match_catalog.black_name, excluded.black_name)
                     WHERE match_catalog.game_id = excluded.game_id
                         AND match_catalog.white_id = excluded.white_id
                         AND match_catalog.white_name = excluded.white_name
                         AND match_catalog.created_at = excluded.created_at
                         AND (match_catalog.black_id IS NULL OR excluded.black_id IS NULL
                             OR (match_catalog.black_id = excluded.black_id AND match_catalog.black_name = excluded.black_name))
                         AND NOT EXISTS (SELECT 1 FROM match_black_reservations
                             WHERE code = excluded.code AND player_id <> excluded.black_id)
                     """)) {
            statement.setString(1, match.code());
            statement.setString(2, match.gameId());
            statement.setString(3, match.white().id());
            statement.setString(4, match.white().name());
            statement.setString(5, match.black() == null ? null : match.black().id());
            statement.setString(6, match.black() == null ? null : match.black().name());
            statement.setString(7, SQLITE_TIMESTAMP.format(match.createdAt()));
            if (statement.executeUpdate() == 0) throw new IllegalStateException("Saved match differs from the game service: " + match.code());
        }
        if (match.black() != null) deleteReservation(connection, match.code(), match.black().id());
    }

    private static void deleteReservation(Connection connection, String code, String playerId) throws SQLException {
        try (var delete = connection.prepareStatement("DELETE FROM match_black_reservations WHERE code = ? AND player_id = ?")) {
            delete.setString(1, code);
            delete.setString(2, playerId);
            delete.executeUpdate();
        }
    }

    private <T> T write(CatalogWrite<T> operation) {
        try (var connection = DriverManager.getConnection(url)) {
            connection.setAutoCommit(false);
            try {
                T result = operation.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                try { connection.rollback(); }
                catch (SQLException failure) { exception.addSuppressed(failure); }
                throw exception;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not write the match catalog.", exception);
        }
    }

    @FunctionalInterface
    private interface CatalogWrite<T> {
        T execute(Connection connection) throws SQLException;
    }
}
