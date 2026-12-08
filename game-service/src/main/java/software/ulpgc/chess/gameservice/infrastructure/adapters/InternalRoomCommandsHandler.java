package software.ulpgc.chess.gameservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.RoomByGameId;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationTime;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.usecases.EnterRoomUseCase;
import software.ulpgc.chess.gameservice.infrastructure.http.ApiMessages;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

public final class InternalRoomCommandsHandler {
    private final byte[] authorization;
    private final CreateRoomOnceUseCase create;
    private final RoomJsonCodec codec;
    private final EnterRoomUseCase enter;
    private final RoomCreationTime roomDates;
    private final RoomByGameId games;

    public InternalRoomCommandsHandler(String coordinatorToken, CreateRoomOnceUseCase create, RoomJsonCodec codec,
                                       EnterRoomUseCase enter, RoomCreationTime roomDates, RoomByGameId games) {
        if (coordinatorToken == null || !coordinatorToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The coordinator token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + coordinatorToken).getBytes(StandardCharsets.UTF_8);
        this.create = Objects.requireNonNull(create);
        this.codec = Objects.requireNonNull(codec);
        this.enter = enter;
        this.roomDates = Objects.requireNonNull(roomDates);
        this.games = Objects.requireNonNull(games);
    }

    public void create(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        if (request.code() == null || !request.code().matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a canonical room code of 1-30 uppercase letters, digits, hyphens or underscores.");
        String gameId = request.gameId();
        if (gameId != null && !isGameUuid(gameId))
            throw new IllegalArgumentException("Use a lowercase UUID for gameId.");
        User creator = new User(request.playerId(), request.name());
        try {
            var room = create.execute(request.operationKey(), request.code(), creator, gameId == null ? request.code() : gameId);
            context.header("Location", "/games/" + room.code());
            HttpResponses.json(context, 201, codec.createdRoom(room, roomDates.createdAt(room.code())));
        } catch (RoomCreationConflictException exception) {
            error(context, 409, exception.getMessage());
        }
    }

    boolean canEnterRooms() { return enter != null; }

    void enter(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        var player = new User(request.playerId(), request.name());
        var code = codec.normalizeRoomCode(request.code());
        var createdAt = roomDates.createdAt(code);
        var room = enter.execute(code, player);
        HttpResponses.json(context, 200, codec.recordedMatch(room, createdAt));
    }

    void readGame(Context context) {
        if (!authorizeCoordinator(context)) return;
        String gameId = context.pathParam("gameId");
        if (!isGameUuid(gameId)) throw new IllegalArgumentException("Use a lowercase UUID for gameId.");
        var room = games.findByGameId(gameId);
        if (room.isEmpty()) {
            error(context, 404, "Game not found.");
            return;
        }
        HttpResponses.json(context, 200, codec.internalGame(room.orElseThrow()));
    }

    private boolean isGameUuid(String gameId) {
        return gameId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    private boolean authorizeCoordinator(Context context) {
        String supplied = context.header("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.header("WWW-Authenticate", "Bearer realm=\"match-coordinator\"");
            error(context, 401, "Coordinator authentication required.");
            return false;
        }
        return true;
    }

    private RoomJsonCodec.InternalRoomCommand readRoomCommand(Context context) throws IOException {
        if (!authorizeCoordinator(context)) return null;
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
        return codec.parseInternalRoomCommand(new String(body, StandardCharsets.UTF_8));
    }

    private void error(Context context, int status, String message) {
        HttpResponses.json(context, status, codec.error(message, null));
    }
}
