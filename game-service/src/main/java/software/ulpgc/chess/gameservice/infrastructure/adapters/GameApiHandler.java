package software.ulpgc.chess.gameservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreation;
import software.ulpgc.chess.gameservice.application.ports.MatchCreator;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.usecases.GetRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.MoveUseCase;
import software.ulpgc.chess.gameservice.infrastructure.http.ApiMessages;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomActionRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

public final class GameApiHandler {
    private final CreateRoomUseCase create;
    private final CreateRoomOnceUseCase createOnce;
    private final GetRoomUseCase get;
    private final MoveUseCase move;
    private final BrowserSessions sessions;
    private final RoomJsonCodec codec;
    private final MatchCreator matches;

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec) {
        this(create, createOnce, get, move, sessions, codec, null);
    }

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec, MatchCreator matches) {
        this.create = Objects.requireNonNull(create);
        this.createOnce = Objects.requireNonNull(createOnce);
        this.get = Objects.requireNonNull(get);
        this.move = Objects.requireNonNull(move);
        this.sessions = Objects.requireNonNull(sessions);
        this.codec = Objects.requireNonNull(codec);
        this.matches = matches;
    }

    public void retrieve(Context context) {
        String code = context.pathParam("id").toUpperCase(Locale.ROOT);
        Room room;
        try {
            room = get.execute(code);
        } catch (IllegalArgumentException exception) {
            error(context, 404, "Game not found.");
            return;
        }
        HttpResponses.json(context, 200, codec.game(room));
    }

    void create(Context context, Object roomLock) throws IOException {
        String body = jsonBody(context);
        if (body == null) return;
        var request = codec.createRequest(body);
        try {
            CreationSession creation;
            synchronized (roomLock) {
                var session = sessions.getOrCreateSession(context);
                if (!session.token.equals(request.token())) {
                    error(context, 403, ApiMessages.INVALID_TOKEN);
                    return;
                }
                User user = new User(session.user.id(), request.name());
                if (request.operationKey() == null) {
                    showCreatedRoom(context, session, user, create.execute(user));
                    return;
                }
                String code = normalizeCreationCode(request.code());
                if (matches == null) {
                    showCreatedRoom(context, session, user, createOnce.execute(request.operationKey(), code, user));
                    return;
                }
                RoomCreation.requireOperationKey(request.operationKey());
                creation = new CreationSession(session, session.code, code, user);
            }

            String gameId = matches.createOnce(request.operationKey(), creation.code(), creation.user());
            synchronized (roomLock) {
                showCoordinatedRoom(context, request.token(), creation, gameId);
            }
        } catch (RoomCreationConflictException exception) {
            error(context, 409, exception.getMessage());
        }
    }

    private void showCoordinatedRoom(Context context, String token, CreationSession creation, String gameId) {
        var session = sessions.findControlSession(context).orElseThrow(SecurityException::new);
        if (session != creation.session() || !session.token.equals(token)) throw new SecurityException();
        sessions.resolvePlayer(context, session);
        if (!session.token.equals(token) || !session.user.id().equals(creation.user().id())) throw new SecurityException();
        if (!Objects.equals(session.code, creation.previousCode()) && !creation.code().equals(session.code))
            throw new IllegalStateException("The selected room changed during creation.");
        Room room;
        try { room = get.execute(creation.code()); }
        catch (IllegalArgumentException exception) { throw new IllegalStateException("The confirmed room is unavailable.", exception); }
        if (!room.game().id().equals(gameId) || !room.white().equals(creation.user()))
            throw new IllegalStateException("The saved room does not match the confirmed creation.");
        showCreatedRoom(context, session, creation.user(), room);
    }

    private void showCreatedRoom(Context context, BrowserSessions.Session session, User user, Room room) {
        session.user = user;
        session.code = room.code();
        context.header("Location", "/games/" + room.code());
        HttpResponses.json(context, 201, codec.game(room));
    }

    private record CreationSession(BrowserSessions.Session session, String previousCode, String code, User user) {}

    public void move(Context context) throws IOException {
        String body = jsonBody(context);
        if (body == null) return;
        var request = codec.moveRequest(body);
        var session = sessions.getOrCreateSession(context);
        if (!session.token.equals(request.token())) {
            error(context, 403, ApiMessages.INVALID_TOKEN);
            return;
        }
        String code = context.pathParam("id").toUpperCase(Locale.ROOT);
        Room room;
        try {
            room = move.execute(code, session.user,
                    RoomActionRequest.parseMove(request.from(), request.to(), request.promotion()));
        } catch (IllegalArgumentException exception) {
            if (!exception.getMessage().startsWith("Room not found:")) throw exception;
            error(context, 404, "Game not found.");
            return;
        }
        HttpResponses.json(context, 200, codec.game(room));
    }

    private String normalizeCreationCode(String code) {
        String normalized = code == null ? "" : code.strip().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a room code of 1-30 letters, digits, hyphens or underscores.");
        return normalized;
    }

    private String jsonBody(Context context) throws IOException {
        String contentType = context.header("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            error(context, 415, "Expected application/json.");
            return null;
        }
        byte[] body = context.bodyInputStream().readNBytes(8193);
        if (body.length > 8192) {
            error(context, 413, ApiMessages.REQUEST_TOO_LARGE);
            return null;
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    public void error(Context context, int status, String message) {
        HttpResponses.json(context, status, codec.error(message, null));
    }
}
