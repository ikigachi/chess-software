package software.ulpgc.chess.gameservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationTime;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomOnceUseCase;
import software.ulpgc.chess.gameservice.application.usecases.EnterRoomUseCase;
import software.ulpgc.chess.gameservice.infrastructure.http.ApiMessages;
import software.ulpgc.chess.gameservice.infrastructure.http.HttpResponses;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomActionRequest;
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

    public InternalRoomCommandsHandler(String coordinatorToken, CreateRoomOnceUseCase create, RoomJsonCodec codec) {
        this(coordinatorToken, create, codec, null, null);
    }

    public InternalRoomCommandsHandler(String coordinatorToken, CreateRoomOnceUseCase create, RoomJsonCodec codec,
                                       EnterRoomUseCase enter, RoomCreationTime roomDates) {
        if (coordinatorToken == null || !coordinatorToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The coordinator token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + coordinatorToken).getBytes(StandardCharsets.UTF_8);
        this.create = Objects.requireNonNull(create);
        this.codec = Objects.requireNonNull(codec);
        this.enter = enter;
        this.roomDates = enter == null ? null : Objects.requireNonNull(roomDates);
    }

    public void create(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        if (request.code() == null || !request.code().matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a canonical room code of 1-30 uppercase letters, digits, hyphens or underscores.");
        User creator = new User(request.playerId(), request.name());
        try {
            var room = create.execute(request.operationKey(), request.code(), creator);
            context.header("Location", "/games/" + room.code());
            HttpResponses.json(context, 201, codec.game(room));
        } catch (RoomCreationConflictException exception) {
            error(context, 409, exception.getMessage());
        }
    }

    boolean canEnterRooms() { return enter != null; }

    void enter(Context context) throws IOException {
        var request = readRoomCommand(context);
        if (request == null) return;
        var entry = new RoomActionRequest("join", request.name(), request.code(), null);
        var createdAt = roomDates.createdAt(entry.code());
        var room = enter.execute(entry.code(), new User(request.playerId(), entry.name()));
        HttpResponses.json(context, 200, codec.recordedMatch(room, createdAt));
    }

    private RoomJsonCodec.InternalRoomCommand readRoomCommand(Context context) throws IOException {
        String supplied = context.header("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.header("WWW-Authenticate", "Bearer realm=\"match-coordinator\"");
            error(context, 401, "Coordinator authentication required.");
            return null;
        }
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
