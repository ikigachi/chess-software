package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

final class InMemoryBrowserSessionStore implements BrowserSessionStore {
    private final Map<String, SavedSession> sessions = new HashMap<>();

    @Override public synchronized Optional<SavedSession> find(String credential) {
        return Optional.ofNullable(sessions.get(credential));
    }

    @Override public synchronized void save(SavedSession session, String newRevision) {
        if (!Objects.equals(revisionOf(session.credential()), session.revision())) throw new SessionChanged();
        if (session.revision() == null && sessions.size() >= CAPACITY)
            throw new IllegalStateException("Too many local sessions");
        sessions.put(session.credential(), session.withRevision(newRevision));
    }

    @Override public synchronized void replace(SavedSession previous, SavedSession session, String newRevision) {
        if (previous.revision() == null || !previous.revision().equals(revisionOf(previous.credential()))
                || sessions.containsKey(session.credential())) throw new SessionChanged();
        sessions.remove(previous.credential());
        sessions.put(session.credential(), session.withRevision(newRevision));
    }

    private String revisionOf(String credential) {
        SavedSession stored = sessions.get(credential);
        return stored == null ? null : stored.revision();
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
