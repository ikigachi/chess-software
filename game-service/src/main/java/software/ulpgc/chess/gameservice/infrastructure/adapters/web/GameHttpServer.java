package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import io.javalin.Javalin;
import io.javalin.http.MethodNotAllowedResponse;
import io.javalin.http.HandlerType;
import io.javalin.http.NotFoundResponse;
import software.ulpgc.chess.gameservice.application.usecases.MoveUseCase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.AccountConflictException;
import software.ulpgc.chess.gameservice.infrastructure.http.ApiMessages;

import java.net.URI;
import java.util.Objects;

public final class GameHttpServer implements AutoCloseable {
    private static final String HEALTH_PATH = "/health";
    private static final String GAMES_PATH = "/games";
    private static final String GAME_PATH = "/games/{id}";
    private static final String STOCKFISH_DUEL_PATH = "/api/stockfish/games/{code}";
    private static final String ROOM_STATE_PATH = "/api/state";
    private static final String ROOM_ENTRY_PATH = "/api/rooms/participants";
    private static final String ROOM_VIEW_PATH = "/api/rooms/view";
    private static final String MATCH_HISTORY_PATH = "/api/matches";
    private static final String INTERNAL_ROOM_ENTRY_PATH = "/internal/rooms/participants";
    private static final String INTERNAL_GAME_PATH = "/internal/games/{gameId}";
    private static final String INTERNAL_BLACK_SEAT_PATH = INTERNAL_GAME_PATH + "/black";
    private final Javalin server;
    private final int port;

    public GameHttpServer(int port, RoomApiHandler rooms, GameApiHandler games, PlayerProfileApiHandler profiles,
                          BrowserAccountApiHandler accounts) {
        this(port, rooms, games, profiles, accounts, null, null, null);
    }

    public GameHttpServer(int port, RoomApiHandler rooms, GameApiHandler games, PlayerProfileApiHandler profiles,
                          BrowserAccountApiHandler accounts, InternalRoomCommandsHandler roomCommands,
                          InternalGameCommandsHandler gameCommands, MatchHistoryApiHandler history) {
        Objects.requireNonNull(rooms);
        Objects.requireNonNull(games);
        Objects.requireNonNull(profiles);
        Objects.requireNonNull(accounts);
        this.port = port;
        Object roomLock = new Object();
        server = Javalin.create(config -> {
            config.http.prefer405over404 = true;
            config.router.ignoreTrailingSlashes = false;
            config.router.handlerWrapper(endpoint -> MATCH_HISTORY_PATH.equals(endpoint.path) ||
                    HEALTH_PATH.equals(endpoint.path) ||
                    ROOM_STATE_PATH.equals(endpoint.path) ||
                    GAME_PATH.equals(endpoint.path) ||
                    endpoint.method == HandlerType.POST && (GAMES_PATH.equals(endpoint.path) || ROOM_ENTRY_PATH.equals(endpoint.path))
                    ? endpoint.handler : context -> {
                        synchronized (roomLock) { endpoint.handler.handle(context); }
                    });
            config.routes.get(HEALTH_PATH, context -> context.status(204));
            config.routes.get(ROOM_STATE_PATH, context -> rooms.showState(context, roomLock));
            config.routes.get("/api/profile", profiles);
            config.routes.put("/api/profile", profiles);
            config.routes.get("/api/session", accounts::loadSession);
            config.routes.post("/api/session", accounts::login);
            config.routes.delete("/api/session", accounts::logout);
            config.routes.post("/api/accounts", accounts::registerAccount);
            config.routes.delete("/api/accounts/current", accounts::deactivateAccount);
            config.routes.get(GAME_PATH, games::retrieve);
            config.routes.put(GAME_PATH, context -> games.move(context, roomLock));
            config.routes.put(STOCKFISH_DUEL_PATH, games::startStockfishDuel);
            config.routes.post(GAMES_PATH, context -> games.create(context, roomLock));
            config.routes.post(ROOM_ENTRY_PATH, context -> rooms.enterRoom(context, roomLock));
            config.routes.delete(ROOM_VIEW_PATH, rooms::stopViewingRoom);
            if (history != null) config.routes.get(MATCH_HISTORY_PATH, context -> history.listCurrentPlayerMatches(context, roomLock));
            if (roomCommands != null) {
                config.routes.post("/internal/rooms", roomCommands::create);
                if (roomCommands.canEnterRooms()) config.routes.post(INTERNAL_ROOM_ENTRY_PATH, roomCommands::enter);
            }
            if (gameCommands != null) {
                config.routes.get(INTERNAL_GAME_PATH, gameCommands::read);
                config.routes.put(INTERNAL_GAME_PATH, gameCommands::create);
                config.routes.put(INTERNAL_BLACK_SEAT_PATH, gameCommands::assignBlack);
            }
            config.routes.exception(NotFoundResponse.class, (exception, context) ->
                    games.error(context, 404, ApiMessages.NOT_FOUND));
            config.routes.exception(MethodNotAllowedResponse.class, (exception, context) -> {
                String allowed = GAMES_PATH.equals(context.path()) ? "POST" : "GET";
                if (context.path().startsWith("/games/") || context.path().equals("/api/profile")) allowed = "GET, PUT";
                if (context.path().startsWith("/api/stockfish/games/")) allowed = "PUT";
                if (context.path().equals("/api/session")) allowed = "GET, POST, DELETE";
                if (context.path().equals("/api/accounts")) allowed = "POST";
                if (context.path().equals("/api/accounts/current") || context.path().equals(ROOM_VIEW_PATH)) allowed = "DELETE";
                if (context.path().equals("/internal/rooms") || context.path().equals(INTERNAL_ROOM_ENTRY_PATH)
                        || context.path().equals(ROOM_ENTRY_PATH)) allowed = "POST";
                if (gameCommands != null && context.path().startsWith("/internal/games/"))
                    allowed = context.path().endsWith("/black") ? "PUT" : "GET, PUT";
                context.header("Allow", allowed);
                games.error(context, 405, ApiMessages.METHOD_NOT_ALLOWED);
            });
            config.routes.exception(IllegalArgumentException.class, (exception, context) -> {
                String message = ROOM_ENTRY_PATH.equals(context.path()) ? ApiMessages.error(exception.getMessage()) : exception.getMessage();
                games.error(context, 400, message);
            });
            config.routes.exception(AccountConflictException.class, (exception, context) ->
                    games.error(context, 409, exception.getMessage()));
            config.routes.exception(MoveUseCase.PositionChanged.class, (exception, context) ->
                    games.error(context, 409, exception.getMessage()));
            config.routes.exception(BrowserAccountApiHandler.InvalidBrowserTokenException.class, (exception, context) ->
                    games.error(context, 403, ApiMessages.INVALID_TOKEN));
            config.routes.exception(SecurityException.class, (exception, context) ->
                    games.error(context, 401, "Sign in again to continue."));
            config.routes.exception(IllegalStateException.class, (exception, context) ->
                    games.error(context, 503, ApiMessages.UNAVAILABLE));
            config.routes.exception(Exception.class, (exception, context) ->
                    games.error(context, 500, ApiMessages.FAILED));
        });
    }

    public void start() { start("127.0.0.1"); }
    public void start(String bindAddress) { server.start(bindAddress, port); }
    public URI uri() { return URI.create("http://127.0.0.1:" + server.port()); }

    @Override public void close() { server.stop(); }
}
