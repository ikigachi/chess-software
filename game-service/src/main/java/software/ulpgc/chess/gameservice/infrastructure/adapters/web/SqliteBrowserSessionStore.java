package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;

final class SqliteBrowserSessionStore implements BrowserSessionStore {
    private final SqliteDatabase database;
    private final BrowserSessionSecrets secrets;

    SqliteBrowserSessionStore(SqliteDatabase database, String encryptionKey) {
        this.database = Objects.requireNonNull(database);
        secrets = new BrowserSessionSecrets(encryptionKey);
    }

    @Override public Optional<SavedSession> find(String credential) {
        byte[] fingerprint = secrets.fingerprint(credential);
        try (var connection = database.openConnection(); var query = connection.prepareStatement("""
                SELECT control_token, player_id, player_name, encrypted_account_token,
                       room_code, last_seen, last_active, revision
                FROM browser_sessions WHERE credential_hash = ?
                """)) {
            query.setBytes(1, fingerprint);
            try (var row = query.executeQuery()) {
                if (!row.next()) return Optional.empty();
                String playerId = row.getString("player_id");
                User user = playerId == null ? null : new User(playerId, row.getString("player_name"));
                return Optional.of(new SavedSession(credential, row.getString("control_token"), user,
                        secrets.decryptAccountToken(fingerprint, row.getBytes("encrypted_account_token")),
                        row.getString("room_code"), row.getLong("last_seen"), row.getLong("last_active"),
                        row.getString("revision")));
            }
        } catch (SQLException | IllegalArgumentException failure) {
            throw new IllegalStateException("Could not read the browser session.", failure);
        }
    }

    @Override public void save(SavedSession session, String newRevision) {
        try (var connection = database.openConnection()) {
            if (session.revision() == null) insert(connection, session, newRevision);
            else update(connection, session, newRevision);
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not save the browser session.", failure);
        }
    }

    private void insert(Connection connection, SavedSession session, String newRevision) throws SQLException {
        byte[] fingerprint = secrets.fingerprint(session.credential());
        try (var insert = connection.prepareStatement("""
                INSERT INTO browser_sessions (control_token, player_id, player_name, encrypted_account_token,
                                              room_code, last_seen, last_active, credential_hash, revision)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?
                WHERE (SELECT COUNT(*) FROM browser_sessions) < ?
                ON CONFLICT(credential_hash) DO NOTHING
                """)) {
            bindSession(insert, session, fingerprint);
            insert.setBytes(8, fingerprint);
            insert.setString(9, newRevision);
            insert.setInt(10, CAPACITY);
            if (insert.executeUpdate() != 1) throw new SessionChanged();
        }
    }

    private void update(Connection connection, SavedSession session, String newRevision) throws SQLException {
        byte[] fingerprint = secrets.fingerprint(session.credential());
        try (var update = connection.prepareStatement("""
                UPDATE browser_sessions SET control_token = ?, player_id = ?, player_name = ?,
                    encrypted_account_token = ?, room_code = ?, last_seen = ?, last_active = ?, revision = ?
                WHERE revision = ? AND credential_hash = ?
                """)) {
            bindSession(update, session, fingerprint);
            update.setString(8, newRevision);
            update.setString(9, session.revision());
            update.setBytes(10, fingerprint);
            if (update.executeUpdate() != 1) throw new SessionChanged();
        }
    }

    private void bindSession(PreparedStatement statement, SavedSession session, byte[] fingerprint) throws SQLException {
        User user = session.user();
        statement.setString(1, session.token());
        statement.setString(2, user == null ? null : user.id());
        statement.setString(3, user == null ? null : user.name());
        statement.setBytes(4, secrets.encryptAccountToken(fingerprint, session.accountToken()));
        statement.setString(5, session.code());
        statement.setLong(6, session.lastSeen());
        statement.setLong(7, session.lastActive());
    }

    @Override public void replace(SavedSession previous, SavedSession session, String newRevision) {
        try (var connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try (var delete = connection.prepareStatement("""
                    DELETE FROM browser_sessions WHERE credential_hash = ? AND revision = ?
                    """)) {
                delete.setBytes(1, secrets.fingerprint(previous.credential()));
                delete.setString(2, previous.revision());
                if (delete.executeUpdate() != 1) throw new SessionChanged();
                insert(connection, session, newRevision);
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not replace the browser session.", failure);
        }
    }

    @Override public void removeExpired(long latestExpiredActivity) {
        try (var connection = database.openConnection(); var delete = connection.prepareStatement("""
                DELETE FROM browser_sessions WHERE last_seen < ?
                """)) {
            delete.setLong(1, latestExpiredActivity);
            delete.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not remove expired browser sessions.", failure);
        }
    }

    @Override public boolean isPresent(String roomCode, String playerId, long earliestActivity) {
        try (var connection = database.openConnection(); var query = connection.prepareStatement("""
                SELECT 1 FROM browser_sessions WHERE room_code = ? AND player_id = ? AND last_active > ? LIMIT 1
                """)) {
            query.setString(1, roomCode);
            query.setString(2, playerId);
            query.setLong(3, earliestActivity);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read player presence.", failure);
        }
    }
}
