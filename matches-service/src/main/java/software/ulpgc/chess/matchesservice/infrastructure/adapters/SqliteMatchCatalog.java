package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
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
        try (var connection = DriverManager.getConnection(url);
             var statement = connection.prepareStatement("""
                     SELECT code, game_id, white_id, white_name, black_id, black_name, created_at
                     FROM match_catalog WHERE code = ?
                     """)) {
            statement.setString(1, code);
            try (var row = statement.executeQuery()) {
                if (!row.next()) return Optional.empty();
                return Optional.of(readMatch(row));
            }
        } catch (SQLException | DateTimeException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not read the match catalog.", exception);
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
        try (var connection = DriverManager.getConnection(url)) {
            record(connection, match);
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not save the match catalog entry.", exception);
        }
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
    }
}
