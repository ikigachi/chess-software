package software.ulpgc.chess.gameservice.infrastructure.adapters;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

final class InMemoryBrowserSessionStore implements BrowserSessionStore {
    private static final int CAPACITY = 512;
    private final Map<String, SavedSession> sessions = new HashMap<>();

    @Override public synchronized Optional<SavedSession> find(String credential) {
        return Optional.ofNullable(sessions.get(credential));
    }

    @Override public synchronized void save(SavedSession session) {
        if (!sessions.containsKey(session.credential()) && sessions.size() >= CAPACITY)
            throw new IllegalStateException("Too many local sessions");
        sessions.put(session.credential(), session);
    }

    @Override public synchronized void replace(String previousCredential, SavedSession session) {
        if (!sessions.containsKey(previousCredential) && !sessions.containsKey(session.credential())
                && sessions.size() >= CAPACITY)
            throw new IllegalStateException("Too many local sessions");
        sessions.remove(previousCredential);
        sessions.put(session.credential(), session);
    }

    @Override public synchronized void removeExpired(long latestExpiredActivity) {
        sessions.values().removeIf(session -> session.lastSeen() < latestExpiredActivity);
    }

    @Override public synchronized boolean isPresent(String roomCode, String playerId, long earliestActivity) {
        for (SavedSession session : sessions.values())
            if (session.user() != null && roomCode.equals(session.code()) && playerId.equals(session.user().id())
                    && session.lastActive() > earliestActivity) return true;
        return false;
    }
}
