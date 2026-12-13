package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.JsonParseException;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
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

    @Override public RecordedMatch createOnce(MatchCreation reservation) {
        byte[] response = reservation.requestedGameId() == null
                ? sendCommand("POST", "/internal/rooms", codec.writeCreationRequest(reservation), 201)
                : sendCommand("PUT", "/internal/games/" + reservation.requestedGameId(),
                codec.writeCoordinatedGameRequest(reservation), 201);
        RecordedMatch match;
        try {
            match = codec.readCreatedMatch(response);
        } catch (IOException | JsonParseException | IllegalArgumentException | DateTimeException exception) {
            throw new IllegalStateException("Invalid game creation response.", exception);
        }
        if (!reservation.matchesGame(match))
            throw new IllegalStateException("Game creation returned a different room, creator or game identifier.");
        return match;
    }

    @Override public RecordedMatch enter(String code, String expectedGameId, User player) {
        byte[] response = sendCommand("POST", "/internal/rooms/participants",
                codec.writeEntryRequest(code, expectedGameId, player), 200);
        try {
            return codec.readRecordedMatch(response);
        } catch (IOException | JsonParseException | IllegalArgumentException | DateTimeException exception) {
            throw new IllegalStateException("Invalid match entry response.", exception);
        }
    }

    private byte[] sendCommand(String method, String path, String json, int expectedStatus) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > 8192) throw new IllegalArgumentException("Room request is too large.");
        var request = http.request(path)
                .header("Authorization", authorization).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body)).build();
        try {
            var response = http.send(request);
            if (expectedStatus == 201 && response.statusCode() == 409) throw new CreationConflict();
            if (expectedStatus == 200 && response.statusCode() == 400)
                throw new EntryRejected(codec.readErrorMessage(response.body()));
            if (response.statusCode() != expectedStatus) throw new IOException("Game request returned HTTP " + response.statusCode() + ".");
            return response.body();
        } catch (IOException | JsonParseException exception) {
            throw new IllegalStateException("The game request could not be confirmed.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The game request was interrupted.", exception);
        }
    }

    @Override public void close() { http.close(); }
}
