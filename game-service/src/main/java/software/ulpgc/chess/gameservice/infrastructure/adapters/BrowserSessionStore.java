package software.ulpgc.chess.gameservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.User;

import java.util.Optional;

interface BrowserSessionStore {
    Optional<SavedSession> find(String credential);
    void save(SavedSession session);
    void replace(String previousCredential, SavedSession session);
    void removeExpired(long latestExpiredActivity);
    boolean isPresent(String roomCode, String playerId, long earliestActivity);

    record SavedSession(String credential, String token, User user, String accountToken, String code,
                        long lastSeen, long lastActive) {}
}
