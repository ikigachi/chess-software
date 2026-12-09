package software.ulpgc.chess.gameservice.infrastructure.adapters;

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
        if (request.code() == null || !request.code().matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a canonical room code of 1-30 uppercase letters, digits, hyphens or underscores.");
        String gameId = request.gameId();
        if (gameId != null) CoordinatorRequests.requireGameUuid(gameId);
        User creator = new User(request.playerId(), request.name());
        try {
            var room = create.execute(request.operationKey(), request.code(), creator, gameId == null ? request.code() : gameId);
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
        var room = enter.execute(code, player);
        HttpResponses.json(context, 200, codec.recordedMatch(room, createdAt));
    }

    private RoomJsonCodec.InternalRoomCommand readRoomCommand(Context context) throws IOException {
        String body = requests.readJson(context);
        return body == null ? null : codec.parseInternalRoomCommand(body);
    }
}
