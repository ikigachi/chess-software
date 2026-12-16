package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import io.javalin.http.Context;
import software.ulpgc.chess.gameservice.application.domain.model.GameCreation;
import software.ulpgc.chess.gameservice.application.ports.GameBlackSeatWriter;
import software.ulpgc.chess.gameservice.application.ports.GameById;
import software.ulpgc.chess.gameservice.application.ports.GameCreationStore;
import software.ulpgc.chess.gameservice.infrastructure.http.CoordinatorRequests;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.io.IOException;
import java.util.Objects;

public final class InternalGameCommandsHandler {
    private final CoordinatorRequests requests;
    private final RoomJsonCodec codec;
    private final GameById games;
    private final GameCreationStore creations;
    private final GameBlackSeatWriter seats;
    private final InternalRoomCommandsHandler rooms;

    public InternalGameCommandsHandler(CoordinatorRequests requests, RoomJsonCodec codec,
                                       GameById games, GameCreationStore creations,
                                       GameBlackSeatWriter seats, InternalRoomCommandsHandler rooms) {
        this.requests = Objects.requireNonNull(requests);
        this.codec = Objects.requireNonNull(codec);
        this.games = Objects.requireNonNull(games);
        this.creations = Objects.requireNonNull(creations);
        this.seats = Objects.requireNonNull(seats);
        this.rooms = Objects.requireNonNull(rooms);
    }

    void create(Context context) throws IOException {
        String body = requests.readJson(context);
        if (body == null) return;
        String gameId = CoordinatorRequests.requireGameUuid(context.pathParam("gameId"));
        var request = codec.parseInternalGameCommand(body);
        if (request.whiteName() != null) {
            rooms.createCoordinatedRoom(context, gameId, request);
            return;
        }
        try {
            var game = creations.createOnce(new GameCreation(request.operationKey(), gameId, request.whiteId(), request.roomCode()));
            context.header("Location", "/internal/games/" + gameId);
            HttpResponses.json(context, 201, codec.internalGame(game));
        } catch (GameCreationStore.Conflict exception) {
            requests.error(context, 409, exception.getMessage());
        }
    }

    void assignBlack(Context context) throws IOException {
        String body = requests.readJson(context);
        if (body == null) return;
        String gameId = CoordinatorRequests.requireGameUuid(context.pathParam("gameId"));
        var assignment = codec.parseInternalSeatCommand(body);
        try {
            var game = seats.assignBlackByGameId(gameId, assignment.whiteId(), assignment.blackId());
            if (game.isEmpty()) {
                requests.error(context, 404, "Game not found.");
                return;
            }
            HttpResponses.json(context, 200, codec.internalGame(game.orElseThrow()));
        } catch (GameBlackSeatWriter.Conflict exception) {
            requests.error(context, 409, exception.getMessage());
        }
    }

    void read(Context context) {
        if (!requests.authorize(context)) return;
        String gameId = CoordinatorRequests.requireGameUuid(context.pathParam("gameId"));
        var game = games.findByGameId(gameId);
        if (game.isEmpty()) {
            requests.error(context, 404, "Game not found.");
            return;
        }
        HttpResponses.json(context, 200, codec.internalGame(game.orElseThrow()));
    }
}
