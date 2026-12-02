package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class SqliteMatchCatalogImporter {
    public int importRooms(Path roomsSnapshot, Path matchesDatabase) {
        Path source = roomsSnapshot.toAbsolutePath().normalize();
        Path target = matchesDatabase.toAbsolutePath().normalize();
        try {
            if (!Files.isRegularFile(source)) throw new IllegalArgumentException("The room snapshot must be an existing file.");
            if (Files.isDirectory(target)) throw new IllegalArgumentException("The match database path must be a file.");
            if (source.equals(target) || Files.exists(target) && Files.isSameFile(source, target))
                throw new IllegalArgumentException("The room snapshot and match database must be different files.");
            Files.createDirectories(target.getParent());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + target)) {
                attachReadOnlySnapshot(connection, source);
                return importCatalog(connection, readCatalogSchema());
            }
        } catch (IOException | SQLException exception) {
            throw new IllegalStateException("Could not import the room catalog.", exception);
        }
    }

    private void attachReadOnlySnapshot(Connection connection, Path source) throws SQLException {
        try (var attach = connection.prepareStatement("ATTACH DATABASE ? AS room_source")) {
            attach.setString(1, source.toUri().toASCIIString() + "?mode=ro");
            attach.executeUpdate();
        }
    }

    private int importCatalog(Connection connection, String schema) throws SQLException {
        connection.setAutoCommit(false);
        try (var statement = connection.createStatement()) {
            statement.executeUpdate(schema);
            int imported = statement.executeUpdate("""
                    INSERT INTO main.match_catalog (code, game_id, white_id, white_name, black_id, black_name, created_at)
                    SELECT code, game_id, white_id, white_name, black_id, black_name, created_at
                    FROM room_source.rooms WHERE 1
                    ON CONFLICT(code) DO NOTHING
                    """);
            try (var mismatches = statement.executeQuery("""
                    SELECT code, game_id, white_id, white_name, black_id, black_name, created_at FROM room_source.rooms
                    EXCEPT
                    SELECT code, game_id, white_id, white_name, black_id, black_name, created_at FROM main.match_catalog
                    LIMIT 1
                    """)) {
                if (mismatches.next())
                    throw new IllegalStateException("Saved match differs from the room snapshot: " + mismatches.getString("code"));
            }
            connection.commit();
            return imported;
        } catch (SQLException | RuntimeException exception) {
            try { connection.rollback(); }
            catch (SQLException rollbackFailure) { exception.addSuppressed(rollbackFailure); }
            throw exception;
        }
    }

    private String readCatalogSchema() throws IOException {
        try (var input = SqliteMatchCatalogImporter.class.getResourceAsStream("/match-catalog-schema.sql")) {
            if (input == null) throw new IOException("Missing database schema resource: match-catalog-schema.sql");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
