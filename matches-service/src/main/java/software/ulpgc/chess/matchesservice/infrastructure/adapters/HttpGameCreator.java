package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.JsonParseException;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.ports.GameCreator;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;

public final class HttpGameCreator implements GameCreator, AutoCloseable {
    private final String authorization;
    private final GameServiceHttp http;
    private final GameJsonCodec codec = new GameJsonCodec();

    public HttpGameCreator(URI origin, String coordinatorToken) {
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
        byte[] body = codec.writeCreationRequest(operationKey, code, creator).getBytes(StandardCharsets.UTF_8);
        if (body.length > 8192) throw new IllegalArgumentException("Room creation request is too large.");
        var request = http.request("/internal/rooms")
                .header("Authorization", authorization).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        try {
            var response = http.send(request);
            if (response.statusCode() == 409) throw new CreationConflict();
            if (response.statusCode() != 201) throw new IOException("Game creation returned HTTP " + response.statusCode() + ".");
            return readCreatedRoom(response.body(), code, creator);
        } catch (IOException exception) {
            throw new IllegalStateException("Game creation could not be confirmed.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Game creation was interrupted.", exception);
        }
    }

    private Room readCreatedRoom(byte[] body, String code, User creator) throws IOException {
        Room room;
        try {
            room = codec.readRoom(body);
        } catch (JsonParseException | IllegalArgumentException exception) {
            throw new IOException("Invalid game creation response.", exception);
        }
        if (!code.equals(room.code()) || !creator.equals(room.white()))
            throw new IOException("Game creation returned a different room or creator.");
        return room;
    }

    @Override public void close() { http.close(); }
}
