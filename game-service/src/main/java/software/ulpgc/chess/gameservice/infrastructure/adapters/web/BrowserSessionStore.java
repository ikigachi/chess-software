package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import software.ulpgc.chess.application.domain.model.User;

import java.util.Optional;

interface BrowserSessionStore {
    int CAPACITY = 512;

    Optional<SavedSession> find(String credential);
    void save(SavedSession session, String newRevision);
    void replace(SavedSession previous, SavedSession session, String newRevision);
    void removeExpired(long latestExpiredActivity);
    boolean isPresent(String roomCode, String playerId, long earliestActivity);

    record SavedSession(String credential, String token, User user, String accountToken, String code,
                        long lastSeen, long lastActive, String revision) {
        SavedSession withRevision(String newRevision) {
            return new SavedSession(credential, token, user, accountToken, code, lastSeen, lastActive, newRevision);
        }
    }

    final class SessionChanged extends IllegalStateException {
        SessionChanged() { super("The browser session changed. Reload the page."); }
    }
}
