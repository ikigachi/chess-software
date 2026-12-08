package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.MatchCreationStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import java.util.UUID;

public final class SqliteMatchCreationStore implements MatchCreationStore {
    private final Path path;
    private final String url;

    public SqliteMatchCreationStore(Path path) {
        this.path = path.toAbsolutePath().normalize();
        url = "jdbc:sqlite:" + this.path;
    }

    public void initializeSchema() {
        try (var schema = SqliteMatchCreationStore.class.getResourceAsStream("/match-schema.sql")) {
            if (schema == null) throw new IOException("Missing database schema resource: match-schema.sql");
            Files.createDirectories(path.getParent());
            try (var connection = openConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("BEGIN IMMEDIATE");
                statement.executeUpdate(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                initializeRequestedGameIds(statement);
                SqliteMatchCatalog.initializeSchema(connection);
                statement.executeUpdate("COMMIT");
            }
        } catch (IOException | SQLException exception) {
            throw new IllegalStateException("Could not initialize match creation storage.", exception);
        }
    }

    private void initializeRequestedGameIds(Statement statement) throws SQLException {
        boolean columnExists;
        try (var columns = statement.executeQuery("""
                SELECT 1 FROM pragma_table_info('match_creations') WHERE name = 'requested_game_id'
                """)) {
            columnExists = columns.next();
        }
        if (!columnExists) statement.executeUpdate("ALTER TABLE match_creations ADD COLUMN requested_game_id TEXT");
        statement.executeUpdate("""
                CREATE UNIQUE INDEX IF NOT EXISTS match_creations_by_requested_game_id ON match_creations(requested_game_id)
                """);
    }

    @Override public MatchCreation reserve(String operationKey, String code, User creator) {
        MatchCreation request = MatchCreation.pending(operationKey, code, creator);
        return writeCreation(connection -> {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO match_creations (operation_key, code, creator_id, creator_name, requested_game_id)
                    SELECT ?, ?, ?, ?, ?
                    WHERE NOT EXISTS (SELECT 1 FROM rejected_match_creations WHERE operation_key = ?)
                    ON CONFLICT DO NOTHING
                    """)) {
                statement.setString(1, request.operationKey());
                statement.setString(2, request.code());
                statement.setString(3, request.creator().id());
                statement.setString(4, request.creator().name());
                statement.setString(5, request.requestedGameId().toString());
                statement.setString(6, request.operationKey());
                statement.executeUpdate();
            }
            var reservation = findByOperationKey(connection, operationKey);
            if (reservation.isEmpty()) {
                if (isRejected(connection, operationKey)) throw CreationConflict.rejectedCreation();
                throw new CreationConflict("The room code is already reserved.");
            }
            MatchCreation stored = reservation.orElseThrow();
            if (!stored.hasSameRequest(request))
                throw new CreationConflict("The operation key is already reserved for a different creation.");
            return stored;
        });
    }

    @Override public void reject(String operationKey) {
        if (operationKey == null || operationKey.isBlank()) throw new IllegalArgumentException("Enter an operation key.");
        writeCreation(connection -> {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO rejected_match_creations (operation_key)
                    SELECT operation_key FROM match_creations WHERE operation_key = ? AND game_id IS NULL
                    ON CONFLICT DO NOTHING
                    """)) {
                statement.setString(1, operationKey);
                statement.executeUpdate();
            }
            if (!isRejected(connection, operationKey))
                throw new IllegalStateException("Only a pending reservation can be rejected.");
            try (var statement = connection.prepareStatement("""
                    DELETE FROM match_creations WHERE operation_key = ? AND game_id IS NULL
                    """)) {
                statement.setString(1, operationKey);
                statement.executeUpdate();
            }
            return null;
        });
    }

    private boolean isRejected(Connection connection, String operationKey) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM rejected_match_creations WHERE operation_key = ?
                """)) {
            statement.setString(1, operationKey);
            try (var result = statement.executeQuery()) { return result.next(); }
        }
    }

    @Override public MatchCreation confirm(String operationKey, RecordedMatch match) {
        if (operationKey == null || operationKey.isBlank()) throw new IllegalArgumentException("Enter an operation key.");
        if (match == null) throw new IllegalArgumentException("Enter the confirmed match.");
        return writeCreation(connection -> {
            try (var statement = connection.prepareStatement("""
                    UPDATE match_creations SET game_id = ?
                    WHERE operation_key = ? AND game_id IS NULL
                        AND (requested_game_id IS NULL OR requested_game_id = ?)
                        AND NOT EXISTS (SELECT 1 FROM match_creations WHERE game_id = ?)
                    """)) {
                statement.setString(1, match.gameId());
                statement.setString(2, operationKey);
                statement.setString(3, match.gameId());
                statement.setString(4, match.gameId());
                statement.executeUpdate();
            }
            MatchCreation stored = findByOperationKey(connection, operationKey)
                    .orElseThrow(() -> new CreationConflict("The operation key has not been reserved."));
            if (!match.gameId().equals(stored.gameId()) || !stored.matchesGame(match))
                throw new CreationConflict("The creation or game identifier is already linked elsewhere.");
            SqliteMatchCatalog.record(connection, match);
            return stored;
        });
    }

    private Optional<MatchCreation> findByOperationKey(Connection connection, String operationKey) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT code, creator_id, creator_name, requested_game_id, game_id FROM match_creations WHERE operation_key = ?
                """)) {
            statement.setString(1, operationKey);
            try (var result = statement.executeQuery()) {
                if (!result.next()) return Optional.empty();
                User creator = new User(result.getString("creator_id"), result.getString("creator_name"));
                String requestedId = result.getString("requested_game_id");
                return Optional.of(new MatchCreation(operationKey, result.getString("code"), creator,
                        requestedId == null ? null : UUID.fromString(requestedId), result.getString("game_id")));
            }
        } catch (IllegalArgumentException exception) {
            throw new SQLException("Stored match creation is invalid.", exception);
        }
    }

    private Connection openConnection() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private MatchCreation writeCreation(CreationWrite write) {
        try (var connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                MatchCreation result = write.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                try { connection.rollback(); }
                catch (SQLException failure) { exception.addSuppressed(failure); }
                throw exception;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not store match creation.", exception);
        }
    }

    @FunctionalInterface
    private interface CreationWrite {
        MatchCreation execute(Connection connection) throws SQLException;
    }
}
