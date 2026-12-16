package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationTime;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.usecases.EnterRoomUseCase;
import software.ulpgc.chess.gameservice.infrastructure.http.CoordinatorRequests;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.io.IOException;
import java.util.Objects;

public final class InternalRoomCommandsHandler {
    private final CoordinatorRequests requests;
    private final CreateRoomOnceUseCase create;
    private final RoomJsonCodec codec;
    private final EnterRoomUseCase enter;
    private final RoomCreationTime roomDates;

    public InternalRoomCommandsHandler(CoordinatorRequests requests, CreateRoomOnceUseCase create, RoomJsonCodec codec,
                                       EnterRoomUseCase enter, RoomCreationTime roomDates) {
        this.requests = Objects.requireNonNull(requests);
        this.create = Objects.requireNonNull(create);
        this.codec = Objects.requireNonNull(codec);
        this.enter = enter;
        this.roomDates = Objects.requireNonNull(roomDates);
    }

    public void create(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        String gameId = request.gameId();
        if (gameId != null) CoordinatorRequests.requireGameUuid(gameId);
        createRoom(context, request.code(), request.operationKey(), request.playerId(), request.name(), gameId);
    }

    void createCoordinatedRoom(Context context, String gameId, RoomJsonCodec.InternalGameCommand request) {
        createRoom(context, request.roomCode(), request.operationKey(), request.whiteId(), request.whiteName(), gameId);
    }

    private void createRoom(Context context, String code, String operationKey, String playerId, String name, String gameId) {
        if (code == null || !code.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a canonical room code of 1-30 uppercase letters, digits, hyphens or underscores.");
        User creator = new User(playerId, name);
        try {
            var room = create.execute(operationKey, code, creator, gameId == null ? code : gameId);
            context.header("Location", "/games/" + room.code());
            HttpResponses.json(context, 201, codec.createdRoom(room, roomDates.createdAt(room.code())));
        } catch (RoomCreationConflictException exception) {
            requests.error(context, 409, exception.getMessage());
        }
    }

    boolean canEnterRooms() { return enter != null; }

    void enter(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        var player = new User(request.playerId(), request.name());
        var code = codec.normalizeRoomCode(request.code());
        var createdAt = roomDates.createdAt(code);
        var room = enter.execute(code, player, request.gameId());
        HttpResponses.json(context, 200, codec.recordedMatch(room, createdAt));
    }

    private RoomJsonCodec.InternalRoomCommand readRoomCommand(Context context) throws IOException {
        String body = requests.readJson(context);
        return body == null ? null : codec.parseInternalRoomCommand(body);
    }
}
