package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.BrowserSessionStore.SavedSession;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.BrowserSessionStore.SessionChanged;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class SqliteBrowserSessionStoreTest {
    @Test void anotherInstanceReadsTheRoomAndAccountBindingAndRejectsStaleUpdates(@TempDir Path directory) throws Exception {
        var database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        var first = new SqliteBrowserSessionStore(database, key);
        var second = new SqliteBrowserSessionStore(database, key);
        var initial = new SavedSession("browser-credential", "challenge", new User("white", "Alice"),
                "account-token", "ROOM01", 100, 90, null);
        first.save(initial, "revision-1");
        SavedSession fromFirst = first.find(initial.credential()).orElseThrow();
        SavedSession fromSecond = second.find(initial.credential()).orElseThrow();
        assertEquals(initial.withRevision("revision-1"), fromSecond);
        assertTrue(second.isPresent("ROOM01", "white", 89));
        assertFalse(second.isPresent("ROOM01", "white", 90));

        try (var connection = database.openConnection(); var query = connection.createStatement();
             var row = query.executeQuery("SELECT credential_hash, encrypted_account_token FROM browser_sessions")) {
            assertTrue(row.next());
            assertEquals(32, row.getBytes("credential_hash").length);
            assertFalse(new String(row.getBytes("encrypted_account_token"), StandardCharsets.ISO_8859_1)
                    .contains(initial.accountToken()));
        }

        var moved = new SavedSession(fromSecond.credential(), fromSecond.token(), fromSecond.user(), fromSecond.accountToken(),
                "ROOM02", 110, 110, fromSecond.revision());
        second.save(moved, "revision-2");
        assertThrows(SessionChanged.class, () -> first.save(fromFirst, "stale"));
        assertEquals(moved.withRevision("revision-2"), first.find(initial.credential()).orElseThrow());
        assertFalse(first.isPresent("ROOM01", "white", 89));
        var signedOut = new SavedSession("new-browser-credential", "new-challenge", null, null, null, 111, 0, null);
        first.replace(moved.withRevision("revision-2"), signedOut, "revision-3");
        assertThrows(SessionChanged.class, () -> second.save(moved.withRevision("revision-2"), "stale"));
        assertTrue(second.find(initial.credential()).isEmpty());
        assertEquals(signedOut.withRevision("revision-3"), second.find(signedOut.credential()).orElseThrow());
        var reopened = new SavedSession(initial.credential(), "fresh-challenge", null, null, null, 111, 0, null);
        second.save(reopened, "revision-4");
        assertThrows(SessionChanged.class, () -> first.save(fromFirst, "stale"));
        assertEquals(reopened.withRevision("revision-4"), first.find(initial.credential()).orElseThrow());
        second.removeExpired(112);
        assertTrue(first.find(signedOut.credential()).isEmpty());
    }
}
