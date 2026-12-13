package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.MethodNotAllowedResponse;
import io.javalin.http.NotFoundResponse;
import software.ulpgc.chess.application.domain.model.Color;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.matchesservice.application.ports.MatchCreationStore;
import software.ulpgc.chess.matchesservice.application.usecases.GetMatchUseCase;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;

import static software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpResponse.sendError;
import static software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpResponse.sendJsonResponse;
import static software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpResponse.UserView;

public final class MatchesHttpServer implements AutoCloseable {
    private final Javalin server;
    private final int port;
    private final GetMatchUseCase matches;

    public MatchesHttpServer(int port, GetMatchUseCase matches) {
        this(port, matches, null);
    }

    public MatchesHttpServer(int port, GetMatchUseCase matches, InternalMatchCommandsHandler commands) {
        this(port, matches, commands, null);
    }

    public MatchesHttpServer(int port, GetMatchUseCase matches, InternalMatchCommandsHandler commands,
                             InternalMatchQueriesHandler queries) {
        this.port = port;
        this.matches = Objects.requireNonNull(matches);
        server = Javalin.create(config -> {
            config.http.prefer405over404 = true;
            config.router.ignoreTrailingSlashes = false;
            config.routes.get("/health", context -> context.status(204));
            config.routes.get("/matches/{code}", this::retrieveMatch);
            if (queries != null) {
                config.routes.get(InternalMatchQueriesHandler.HISTORY_PATH, queries::listPlayerMatches);
                config.routes.get(InternalMatchQueriesHandler.CATALOG_PATH, queries::readRecordedMatch);
            }
            if (commands != null) {
                config.routes.post(InternalMatchCommandsHandler.CREATION_PATH, commands::create);
                if (commands.canEnterMatches()) config.routes.post(InternalMatchCommandsHandler.ENTRY_PATH, commands::enter);
            }
            config.routes.exception(MatchCreationStore.CreationConflict.class, (exception, context) ->
                    sendError(context, 409, exception.getMessage()));
            config.routes.exception(IllegalArgumentException.class, (exception, context) ->
                    sendError(context, 400, exception.getMessage()));
            config.routes.exception(IllegalStateException.class, (exception, context) -> {
                String message = InternalMatchCommandsHandler.CREATION_PATH.equals(context.path())
                        ? "Match creation could not be confirmed. Retry the same request."
                        : "The match request could not be completed. Try again later.";
                sendError(context, 503, message);
            });
            config.routes.exception(NotFoundResponse.class, (exception, context) ->
                    sendError(context, 404, "Not found"));
            config.routes.exception(MethodNotAllowedResponse.class, (exception, context) -> {
                boolean command = InternalMatchCommandsHandler.CREATION_PATH.equals(context.path())
                        || InternalMatchCommandsHandler.ENTRY_PATH.equals(context.path());
                context.header("Allow", command ? "POST" : "GET");
                sendError(context, 405, "Method not allowed");
            });
            config.routes.exception(Exception.class, (exception, context) ->
                    sendError(context, 500, "Could not process the match request."));
        });
    }

    private void retrieveMatch(Context context) {
        var match = matches.findByCode(context.pathParam("code"));
        if (match.isEmpty()) {
            sendError(context, 404, "Match not found.");
            return;
        }
        var details = match.orElseThrow();
        Room room = details.room();
        var state = room.game().state();
        sendJsonResponse(context, 200, new MatchView(room.code(), room.game().id(), details.createdAt().map(Instant::toString).orElse(null),
                UserView.from(room.white()), UserView.from(room.black()),
                state.turn().name(), state.isInCheck(), state.winner().map(Color::name).orElse(null),
                state.isStalemate(), room.game().moves().size()));
    }

    public void start() { start("127.0.0.1"); }
    public void start(String bindAddress) { server.start(bindAddress, port); }
    public URI uri() { return URI.create("http://127.0.0.1:" + server.port()); }
    @Override public void close() { server.stop(); }

    private record MatchView(String code, String gameId, String createdAt, UserView white, UserView black, String turn,
                             boolean inCheck, String winner, boolean stalemate, int moveCount) {}
}
