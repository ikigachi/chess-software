package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.JsonParseException;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.GameCreator;
import software.ulpgc.chess.matchesservice.application.ports.GameRoomEntry;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;

public final class HttpGameCommands implements GameCreator, GameRoomEntry, AutoCloseable {
    private final String authorization;
    private final GameServiceHttp http;
    private final GameJsonCodec codec = new GameJsonCodec();

    public HttpGameCommands(URI origin, String coordinatorToken) {
        if (coordinatorToken == null || !coordinatorToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The coordinator token must contain 32-128 URL-safe characters.");
        authorization = "Bearer " + coordinatorToken;
        http = new GameServiceHttp(origin);
    }

    @Override public Room createOnce(String operationKey, String code, User creator) {
        if (operationKey == null || operationKey.isBlank() || operationKey.length() > 128)
            throw new IllegalArgumentException("Enter an operation key between 1 and 128 characters.");
        if (code == null || !code.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Enter a canonical room code.");
        if (creator == null) throw new IllegalArgumentException("Enter the room creator.");
        byte[] response = sendCommand("/internal/rooms", codec.writeCreationRequest(operationKey, code, creator), 201);
        Room room = readRoomResponse(response);
        if (!code.equals(room.code()) || !creator.equals(room.white()))
            throw new IllegalStateException("Game creation returned a different room or creator.");
        return room;
    }

    @Override public RecordedMatch enter(String code, User player) {
        byte[] response = sendCommand("/internal/rooms/participants", codec.writeEntryRequest(code, player), 200);
        try {
            return codec.readRecordedMatch(response);
        } catch (IOException | JsonParseException | IllegalArgumentException | DateTimeException exception) {
            throw new IllegalStateException("Invalid match entry response.", exception);
        }
    }

    private byte[] sendCommand(String path, String json, int expectedStatus) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > 8192) throw new IllegalArgumentException("Room request is too large.");
        var request = http.request(path)
                .header("Authorization", authorization).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        try {
            var response = http.send(request);
            if (expectedStatus == 201 && response.statusCode() == 409) throw new CreationConflict();
            if (expectedStatus == 200 && response.statusCode() == 400)
                throw new IllegalArgumentException(codec.readErrorMessage(response.body()));
            if (response.statusCode() != expectedStatus) throw new IOException("Game request returned HTTP " + response.statusCode() + ".");
            return response.body();
        } catch (IOException | JsonParseException exception) {
            throw new IllegalStateException("The game request could not be confirmed.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The game request was interrupted.", exception);
        }
    }

    private Room readRoomResponse(byte[] body) {
        try {
            return codec.readRoom(body);
        } catch (IOException | JsonParseException | IllegalArgumentException exception) {
            throw new IllegalStateException("Invalid game response.", exception);
        }
    }

    @Override public void close() { http.close(); }
}
