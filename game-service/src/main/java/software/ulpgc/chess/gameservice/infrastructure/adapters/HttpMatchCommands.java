package software.ulpgc.chess.gameservice.infrastructure.adapters;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.MatchCreator;
import software.ulpgc.chess.gameservice.application.ports.MatchRoomEntry;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

public final class HttpMatchCommands implements MatchCreator, MatchRoomEntry, AutoCloseable {
    private final URI origin;
    private final String authorization;
    private final HttpClient client;
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public HttpMatchCommands(URI origin, String gatewayToken) {
        if (origin == null || origin.getScheme() == null || !Set.of("http", "https").contains(origin.getScheme())
                || origin.getHost() == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                || origin.getRawFragment() != null || !Set.of("", "/").contains(origin.getPath()))
            throw new IllegalArgumentException("Matches service must be an HTTP origin.");
        if (gatewayToken == null || !gatewayToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The gateway token must contain 32-128 URL-safe characters.");
        this.origin = origin;
        authorization = "Bearer " + gatewayToken;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override public String createOnce(String operationKey, String code, User creator) {
        return sendCommand("/internal/matches", code, new CreationRequest(operationKey, code, creator.id(), creator.name()), 201);
    }

    @Override public String enter(String code, User player) {
        return sendCommand("/internal/matches/participants", code, new EntryRequest(code, player.id(), player.name()), 200);
    }

    private String sendCommand(String path, String code, Object command, int expectedStatus) {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(6))
                .header("Content-Type", "application/json").header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(command), StandardCharsets.UTF_8)).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 8192));
            if (expectedStatus == 201 && response.statusCode() == 409)
                throw new RoomCreationConflictException("The creation key or room code is already in use.");
            if (expectedStatus == 200 && response.statusCode() == 400)
                throw new IllegalArgumentException(readRejection(response.body()));
            if (response.statusCode() != expectedStatus) throw new IOException("Match service returned HTTP " + response.statusCode() + ".");
            var fields = gson.fromJson(new String(response.body(), StandardCharsets.UTF_8), JsonObject.class);
            if (!code.equals(requireResponseString(fields, "code"))) throw new IOException("Match service returned a different code.");
            return requireResponseString(fields, "gameId");
        } catch (IOException | JsonParseException exception) {
            throw new IllegalStateException("The match request could not be confirmed.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The match request was interrupted.", exception);
        }
    }

    private String readRejection(byte[] body) throws IOException {
        var fields = gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
        return requireResponseString(fields, "message");
    }

    private String requireResponseString(JsonObject fields, String name) throws IOException {
        var value = fields == null ? null : fields.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IOException("Match confirmation has no valid " + name + ".");
        return value.getAsString();
    }

    @Override public void close() { client.close(); }

    private record CreationRequest(String operationKey, String code, String playerId, String name) {}
    private record EntryRequest(String code, String playerId, String name) {}
}
