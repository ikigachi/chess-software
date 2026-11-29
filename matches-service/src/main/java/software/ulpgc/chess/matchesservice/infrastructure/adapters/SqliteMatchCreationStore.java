package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.matchesservice.application.ports.MatchCreationStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Optional;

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
                statement.executeUpdate(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException | SQLException exception) {
            throw new IllegalStateException("Could not initialize match creation storage.", exception);
        }
    }

    @Override public MatchCreation reserve(String operationKey, String code, User creator) {
        MatchCreation request = MatchCreation.pending(operationKey, code, creator);
        return writeCreation(connection -> {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO match_creations (operation_key, code, creator_id, creator_name)
                    VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """)) {
                statement.setString(1, request.operationKey());
                statement.setString(2, request.code());
                statement.setString(3, request.creator().id());
                statement.setString(4, request.creator().name());
                statement.executeUpdate();
            }
            MatchCreation stored = findByOperationKey(connection, operationKey)
                    .orElseThrow(() -> new CreationConflict("The room code is already reserved."));
            if (!stored.hasSameRequest(request))
                throw new CreationConflict("The operation key is already reserved for a different creation.");
            return stored;
        });
    }

    @Override public MatchCreation confirm(String operationKey, String gameId) {
        if (operationKey == null || operationKey.isBlank()) throw new IllegalArgumentException("Enter an operation key.");
        if (gameId == null || gameId.isBlank()) throw new IllegalArgumentException("Enter a game identifier.");
        return writeCreation(connection -> {
            try (var statement = connection.prepareStatement("""
                    UPDATE match_creations SET game_id = ?
                    WHERE operation_key = ? AND game_id IS NULL
                        AND NOT EXISTS (SELECT 1 FROM match_creations WHERE game_id = ?)
                    """)) {
                statement.setString(1, gameId);
                statement.setString(2, operationKey);
                statement.setString(3, gameId);
                statement.executeUpdate();
            }
            MatchCreation stored = findByOperationKey(connection, operationKey)
                    .orElseThrow(() -> new CreationConflict("The operation key has not been reserved."));
            if (!gameId.equals(stored.gameId()))
                throw new CreationConflict("The creation or game identifier is already linked elsewhere.");
            return stored;
        });
    }

    private Optional<MatchCreation> findByOperationKey(Connection connection, String operationKey) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT code, creator_id, creator_name, game_id FROM match_creations WHERE operation_key = ?
                """)) {
            statement.setString(1, operationKey);
            try (var result = statement.executeQuery()) {
                if (!result.next()) return Optional.empty();
                User creator = new User(result.getString("creator_id"), result.getString("creator_name"));
                return Optional.of(new MatchCreation(operationKey, result.getString("code"), creator, result.getString("game_id")));
            }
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
