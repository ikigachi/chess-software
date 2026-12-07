package software.ulpgc.chess.gameservice.infrastructure.adapters;

import io.javalin.http.Context;
import io.javalin.http.Handler;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.ports.MatchRoomEntry;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.http.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class RoomApiHandler implements Handler {
    private final GetRoomUseCase get;
    private final EnterRoomUseCase enter;
    private final BrowserSessions sessions;
    private final RoomJsonCodec codec;
    private final MatchRoomEntry matches;

    public RoomApiHandler(GetRoomUseCase get, EnterRoomUseCase enter, BrowserSessions sessions, RoomJsonCodec codec) {
        this(get, enter, sessions, codec, null);
    }

    public RoomApiHandler(GetRoomUseCase get, EnterRoomUseCase enter, BrowserSessions sessions, RoomJsonCodec codec,
                          MatchRoomEntry matches) {
        this.get = Objects.requireNonNull(get);
        this.enter = Objects.requireNonNull(enter);
        this.sessions = Objects.requireNonNull(sessions);
        this.codec = Objects.requireNonNull(codec);
        this.matches = matches;
    }

    void enterRoom(Context context, Object roomLock) throws IOException {
        String body = readJsonRequest(context);
        if (body == null) return;
        var fields = codec.parseRoomEntryRequest(body);
        BrowserSessions.Session session;
        String previousCode;
        String code;
        User player;
        synchronized (roomLock) {
            session = sessions.getOrCreateSession(context);
            if (!session.token.equals(fields.token())) {
                error(context, 403, ApiMessages.INVALID_TOKEN, session);
                return;
            }
            player = new User(session.user.id(), fields.name());
            code = codec.normalizeRoomCode(fields.code());
            if (matches == null) {
                showJoinedRoom(context, session, player, enter.execute(code, player));
                return;
            }
            previousCode = session.code;
        }

        String gameId = matches.enter(code, player);
        synchronized (roomLock) {
            sessions.verifyRoomSelection(context, session, fields.token(), player, previousCode, code);
            Room room;
            try { room = get.execute(code); }
            catch (IllegalArgumentException exception) { throw new IllegalStateException("The joined room is unavailable.", exception); }
            if (!room.game().id().equals(gameId) || !room.hasPlayer(player))
                throw new IllegalStateException("The saved room does not match the confirmed entry.");
            showJoinedRoom(context, session, player, room);
        }
    }

    private void showJoinedRoom(Context context, BrowserSessions.Session session, User player, Room room) {
        session.user = player;
        session.code = room.code();
        snapshot(context, session, room, "You are in room " + room.code() + ".");
    }

    void stopViewingRoom(Context context) throws IOException {
        String body = readJsonRequest(context);
        if (body == null) return;
        String token = codec.readRoomViewToken(body);
        var session = sessions.findActiveSession(context).orElseThrow(SecurityException::new);
        if (!session.token.equals(token)) {
            error(context, 403, ApiMessages.INVALID_TOKEN, session);
            return;
        }
        session.code = null;
        sessions.markSessionActive(session);
        snapshot(context, session, null, ApiMessages.ROOM_VIEW_CLEARED);
    }

    private String readJsonRequest(Context context) throws IOException {
        String contentType = context.header("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            error(context, 415, "Expected application/json.", null);
            return null;
        }
        byte[] body = context.bodyInputStream().readNBytes(8193);
        if (body.length > 8192) {
            error(context, 413, ApiMessages.REQUEST_TOO_LARGE, null);
            return null;
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    @Override public void handle(Context context) {
        BrowserSessions.Session session = null;
        try {
            session = sessions.getOrCreateSession(context);
            snapshot(context, session, current(session), "");
        } catch (SecurityException exception) {
            error(context, 401, "Sign in again to continue.", null);
        } catch (IllegalArgumentException exception) {
            error(context, 400, ApiMessages.error(exception.getMessage()), session);
        } catch (IllegalStateException exception) {
            error(context, 503, ApiMessages.UNAVAILABLE, session);
        } catch (RuntimeException exception) {
            error(context, 500, ApiMessages.FAILED, session);
        }
    }

    private Room current(BrowserSessions.Session session) {
        return session.code == null ? null : get.execute(session.code);
    }

    private void snapshot(Context context, BrowserSessions.Session session, Room room, String message) {
        boolean whiteConnected = room != null && sessions.isPresent(room.code(), room.white());
        boolean blackConnected = room != null && (StockfishDuelUseCases.isStockfishDuel(room)
                || sessions.isPresent(room.code(), room.black()));
        HttpResponses.json(context, 200, codec.snapshot(room, session.user, session.token, message,
                whiteConnected, blackConnected));
    }

    private void error(Context context, int status, String message, BrowserSessions.Session session) {
        HttpResponses.json(context, status, codec.error(message, session == null ? null : session.token));
    }

}
