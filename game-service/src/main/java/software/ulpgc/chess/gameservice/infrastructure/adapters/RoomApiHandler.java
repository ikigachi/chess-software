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
    private final CreateRoomUseCase create;
    private final GetRoomUseCase get;
    private final EnterRoomUseCase enter;
    private final MoveUseCase move;
    private final BrowserSessions sessions;
    private final RoomJsonCodec codec;
    private final MatchRoomEntry matches;

    public RoomApiHandler(CreateRoomUseCase create, GetRoomUseCase get, EnterRoomUseCase enter,
                          MoveUseCase move, BrowserSessions sessions, RoomJsonCodec codec) {
        this(create, get, enter, move, sessions, codec, null);
    }

    public RoomApiHandler(CreateRoomUseCase create, GetRoomUseCase get, EnterRoomUseCase enter,
                          MoveUseCase move, BrowserSessions sessions, RoomJsonCodec codec, MatchRoomEntry matches) {
        this.create = Objects.requireNonNull(create);
        this.get = Objects.requireNonNull(get);
        this.enter = Objects.requireNonNull(enter);
        this.move = Objects.requireNonNull(move);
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
        RoomActionRequest request;
        User player;
        synchronized (roomLock) {
            session = sessions.getOrCreateSession(context);
            if (!session.token.equals(fields.token())) {
                error(context, 403, ApiMessages.INVALID_TOKEN, session);
                return;
            }
            request = new RoomActionRequest("join", fields.name(), fields.code(), null);
            player = new User(session.user.id(), request.name());
            if (matches == null) {
                showJoinedRoom(context, session, request, player, enter.execute(request.code(), player));
                return;
            }
            previousCode = session.code;
        }

        String gameId = matches.enter(request.code(), player);
        synchronized (roomLock) {
            sessions.verifyRoomSelection(context, session, fields.token(), player, previousCode, request.code());
            Room room;
            try { room = get.execute(request.code()); }
            catch (IllegalArgumentException exception) { throw new IllegalStateException("The joined room is unavailable.", exception); }
            if (!room.game().id().equals(gameId) || !room.hasPlayer(player))
                throw new IllegalStateException("The saved room does not match the confirmed entry.");
            showJoinedRoom(context, session, request, player, room);
        }
    }

    private void showJoinedRoom(Context context, BrowserSessions.Session session, RoomActionRequest request, User player, Room room) {
        session.user = player;
        session.code = room.code();
        snapshot(context, session, room, ApiMessages.success(request, room));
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
        clearRoomView(session);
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

    @Override public void handle(Context context) throws IOException {
        BrowserSessions.Session session = null;
        try {
            session = sessions.getOrCreateSession(context);
            if (context.path().equals("/api/state")) {
                snapshot(context, session, current(session), "");
                return;
            }
            byte[] body = context.bodyInputStream().readNBytes(8193);
            if (body.length > 8192) { error(context, 413, ApiMessages.REQUEST_TOO_LARGE, session); return; }
            Map<String, String> fields = FormData.decode(new String(body, StandardCharsets.UTF_8));
            if (!session.token.equals(fields.get("token"))) {
                error(context, 403, ApiMessages.INVALID_TOKEN, session);
                return;
            }
            RoomActionRequest request = RoomActionRequest.from(fields);
            Room room = action(session, request);
            snapshot(context, session, room, ApiMessages.success(request, room));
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

    private Room action(BrowserSessions.Session session, RoomActionRequest request) {
        return switch (request.action()) {
            case "create", "join" -> {
                User user = new User(session.user.id(), request.name());
                Room room = request.action().equals("create") ? create.execute(user) : enter.execute(request.code(), user);
                session.user = user;
                session.code = room.code();
                yield room;
            }
            case "move" -> {
                if (session.code == null) throw new IllegalArgumentException("Enter the room code.");
                yield move.execute(session.code, session.user, request.move());
            }
            case "refresh" -> current(session);
            case "leave" -> { clearRoomView(session); yield null; }
            default -> throw new IllegalArgumentException("Unknown action.");
        };
    }

    private void clearRoomView(BrowserSessions.Session session) { session.code = null; }

    private Room current(BrowserSessions.Session session) {
        return session.code == null ? null : get.execute(session.code);
    }

    private void snapshot(Context context, BrowserSessions.Session session, Room room, String message) {
        boolean whiteConnected = room != null && sessions.isPresent(room.code(), room.white());
        boolean blackConnected = room != null && sessions.isPresent(room.code(), room.black());
        HttpResponses.json(context, 200, codec.snapshot(room, session.user, session.token, message,
                whiteConnected, blackConnected));
    }

    private void error(Context context, int status, String message, BrowserSessions.Session session) {
        HttpResponses.json(context, status, codec.error(message, session == null ? null : session.token));
    }

}
