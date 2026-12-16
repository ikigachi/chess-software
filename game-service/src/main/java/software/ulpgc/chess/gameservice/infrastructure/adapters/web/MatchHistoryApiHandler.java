package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.MatchHistoryReader;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.util.Objects;

public final class MatchHistoryApiHandler {
    private final MatchHistoryReader matches;
    private final BrowserSessions sessions;
    private final RoomJsonCodec codec;

    public MatchHistoryApiHandler(MatchHistoryReader matches, BrowserSessions sessions, RoomJsonCodec codec) {
        this.matches = Objects.requireNonNull(matches);
        this.sessions = Objects.requireNonNull(sessions);
        this.codec = Objects.requireNonNull(codec);
    }

    void listCurrentPlayerMatches(Context context, Object roomLock) {
        HistorySession request;
        synchronized (roomLock) {
            var session = sessions.findActiveSession(context).orElseThrow(SecurityException::new);
            request = new HistorySession(session, session.token(), session.user());
        }

        String history = codec.matchHistory(matches.findByPlayer(request.player()));
        synchronized (roomLock) {
            sessions.verifyActivePlayer(context, request.session(), request.token(), request.player());
            HttpResponses.json(context, 200, history);
        }
    }

    private record HistorySession(BrowserSessions.Session session, String token, User player) {}
}
