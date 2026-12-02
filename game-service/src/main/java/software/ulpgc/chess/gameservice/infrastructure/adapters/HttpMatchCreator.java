package software.ulpgc.chess.gameservice.infrastructure.adapters;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.MatchCreator;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

public final class HttpMatchCreator implements MatchCreator, AutoCloseable {
    private final URI endpoint;
    private final String authorization;
    private final HttpClient client;
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public HttpMatchCreator(URI origin, String gatewayToken) {
        if (origin == null || origin.getScheme() == null || !Set.of("http", "https").contains(origin.getScheme())
                || origin.getHost() == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                || origin.getRawFragment() != null || !Set.of("", "/").contains(origin.getPath()))
            throw new IllegalArgumentException("Matches service must be an HTTP origin.");
        if (gatewayToken == null || !gatewayToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The gateway token must contain 32-128 URL-safe characters.");
        endpoint = origin.resolve("/internal/matches");
        authorization = "Bearer " + gatewayToken;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override public String createOnce(String operationKey, String code, User creator) {
        var creation = new CreationRequest(operationKey, code, creator.id(), creator.name());
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(6))
                .header("Content-Type", "application/json").header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(creation), StandardCharsets.UTF_8)).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 8192));
            if (response.statusCode() == 409) throw new RoomCreationConflictException("The creation key or room code is already in use.");
            if (response.statusCode() != 201) throw new IOException("Match creation returned HTTP " + response.statusCode() + ".");
            var fields = gson.fromJson(new String(response.body(), StandardCharsets.UTF_8), JsonObject.class);
            if (!code.equals(requireResponseString(fields, "code"))) throw new IOException("Match creation returned a different code.");
            return requireResponseString(fields, "gameId");
        } catch (IOException | JsonParseException exception) {
            throw new IllegalStateException("Match creation could not be confirmed.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Match creation was interrupted.", exception);
        }
    }

    private String requireResponseString(JsonObject fields, String name) throws IOException {
        var value = fields == null ? null : fields.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IOException("Match confirmation has no valid " + name + ".");
        return value.getAsString();
    }

    @Override public void close() { client.close(); }

    private record CreationRequest(String operationKey, String code, String playerId, String name) {}
}
