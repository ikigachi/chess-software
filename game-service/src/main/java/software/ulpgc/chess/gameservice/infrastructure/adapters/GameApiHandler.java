package software.ulpgc.chess.gameservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreation;
import software.ulpgc.chess.gameservice.application.ports.MatchCreator;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.usecases.GetRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.MoveUseCase;
import software.ulpgc.chess.gameservice.application.usecases.StockfishDuelUseCases;
import software.ulpgc.chess.gameservice.infrastructure.http.ApiMessages;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

public final class GameApiHandler {
    private final CreateRoomUseCase create;
    private final CreateRoomOnceUseCase createOnce;
    private final GetRoomUseCase get;
    private final GetRoomUseCase gameQuery;
    private final MoveUseCase move;
    private final BrowserSessions sessions;
    private final RoomJsonCodec codec;
    private final MatchCreator matches;
    private final StockfishDuelUseCases duels;

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec) {
        this(create, createOnce, get, move, sessions, codec, null);
    }

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec, MatchCreator matches) {
        this(create, createOnce, get, move, sessions, codec, matches, null);
    }

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec, MatchCreator matches, StockfishDuelUseCases duels) {
        this(create, createOnce, get, move, sessions, codec, matches, duels, get);
    }

    public GameApiHandler(CreateRoomUseCase create, CreateRoomOnceUseCase createOnce, GetRoomUseCase get, MoveUseCase move,
                          BrowserSessions sessions, RoomJsonCodec codec, MatchCreator matches, StockfishDuelUseCases duels,
                          GetRoomUseCase gameQuery) {
        this.create = Objects.requireNonNull(create);
        this.createOnce = Objects.requireNonNull(createOnce);
        this.get = Objects.requireNonNull(get);
        this.gameQuery = Objects.requireNonNull(gameQuery);
        this.move = Objects.requireNonNull(move);
        this.sessions = Objects.requireNonNull(sessions);
        this.codec = Objects.requireNonNull(codec);
        this.matches = matches;
        this.duels = duels;
    }

    public void retrieve(Context context) {
        String code = context.pathParam("id").toUpperCase(Locale.ROOT);
        Room room;
        try {
            room = gameQuery.execute(code);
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
                if (!session.token().equals(request.token())) {
                    error(context, 403, ApiMessages.INVALID_TOKEN);
                    return;
                }
                User user = new User(session.user().id(), request.name());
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
                creation = new CreationSession(session, session.code(), code, user);
            }

            String gameId = matches.createOnce(request.operationKey(), creation.code(), creation.user());
            Room room;
            try { room = gameQuery.readConfirmedRoom(creation.code()); }
            catch (IllegalArgumentException exception) { throw new IllegalStateException("The confirmed room is unavailable.", exception); }
            synchronized (roomLock) {
                showCoordinatedRoom(context, request.token(), creation, gameId, room);
            }
        } catch (RoomCreationConflictException exception) {
            error(context, 409, exception.getMessage());
        }
    }

    private void showCoordinatedRoom(Context context, String token, CreationSession creation, String gameId, Room room) {
        var session = sessions.verifyRoomSelection(context, creation.session(), token, creation.user(), creation.previousCode(), creation.code());
        if (!room.game().id().equals(gameId) || !room.white().equals(creation.user()))
            throw new IllegalStateException("The saved room does not match the confirmed creation.");
        showCreatedRoom(context, session, creation.user(), room);
    }

    private void showCreatedRoom(Context context, BrowserSessions.Session session, User user, Room room) {
        sessions.selectRoom(session, user, room.code());
        context.header("Location", "/games/" + room.code());
        HttpResponses.json(context, 201, codec.game(room));
    }

    private record CreationSession(BrowserSessions.Session session, String previousCode, String code, User user) {}

    void startStockfishDuel(Context context) throws IOException {
        String body = jsonBody(context);
        if (body == null) return;
        if (duels == null) throw new IllegalStateException("Stockfish is unavailable.");
        var request = codec.createRequest(body);
        var session = sessions.getOrCreateSession(context);
        if (!session.token().equals(request.token())) {
            error(context, 403, ApiMessages.INVALID_TOKEN);
            return;
        }
        String code = normalizeCreationCode(context.pathParam("code"));
        User player = new User(session.user().id(), request.name());
        try {
            showCreatedRoom(context, session, player, duels.createOrResume(code, player));
        } catch (RoomCreationConflictException exception) {
            error(context, 409, exception.getMessage());
        }
    }

    void move(Context context, Object roomLock) throws IOException {
        String body = jsonBody(context);
        if (body == null) return;
        var request = codec.moveRequest(body);
        String code = context.pathParam("id").toUpperCase(Locale.ROOT);
        BrowserSessions.Session session;
        User player;
        Room room;
        GameWithSeats expected;
        Move requestedMove;
        synchronized (roomLock) {
            session = sessions.getOrCreateSession(context);
            if (!session.token().equals(request.token())) {
                error(context, 403, ApiMessages.INVALID_TOKEN);
                return;
            }
            player = session.user();
            requestedMove = request.toMove();
            try {
                room = get.execute(code);
            } catch (IllegalArgumentException exception) {
                error(context, 404, "Game not found.");
                return;
            }
            expected = GameWithSeats.from(room);
            if (!StockfishDuelUseCases.isStockfishDuel(room)) {
                respondWithTurn(context, room, move.execute(expected, player.id(), requestedMove));
                return;
            }
        }
        if (duels == null) throw new IllegalStateException("Stockfish is unavailable.");
        Game updated = duels.prepareTurn(expected, player.id(), requestedMove);
        synchronized (roomLock) {
            sessions.verifyActivePlayer(context, session, request.token(), player);
            if (!duels.saveTurnIfCurrent(expected, updated)) {
                error(context, 409, "The game has changed. Reload the board before moving.");
                return;
            }
            respondWithTurn(context, room, updated);
        }
    }

    private void respondWithTurn(Context context, Room room, Game updated) {
        HttpResponses.json(context, 200, codec.game(new Room(room.code(), room.white(), room.black(), updated)));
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
