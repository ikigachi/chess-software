package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.*;
import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.ports.GameCreator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

public final class InternalMatchCreationApiHandler {
    static final String PATH = "/internal/matches";
    private final byte[] authorization;
    private final GameCreator games;
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public InternalMatchCreationApiHandler(String gatewayToken, GameCreator games) {
        if (gatewayToken == null || !gatewayToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The gateway token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + gatewayToken).getBytes(StandardCharsets.UTF_8);
        this.games = Objects.requireNonNull(games);
    }

    void create(Context context) throws IOException {
        String supplied = context.header("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.header("WWW-Authenticate", "Bearer realm=\"game-gateway\"");
            MatchesHttpResponse.sendError(context, 401, "Game gateway authentication required.");
            return;
        }
        String contentType = context.header("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            MatchesHttpResponse.sendError(context, 415, "Expected application/json.");
            return;
        }
        byte[] body = context.bodyInputStream().readNBytes(8193);
        if (body.length > 8192) {
            MatchesHttpResponse.sendError(context, 413, "Request too large.");
            return;
        }
        JsonObject fields = parseJsonRequest(body);
        User creator = new User(requireString(fields, "playerId"), requireString(fields, "name"));
        var room = games.createOnce(requireString(fields, "operationKey"), requireString(fields, "code"), creator);
        MatchesHttpResponse.sendJsonResponse(context, 201, new CreationView(room.code(), room.game().id()));
    }

    private JsonObject parseJsonRequest(byte[] body) {
        try {
            JsonObject fields = gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
            if (fields == null) throw new IllegalArgumentException("Expected a JSON object.");
            return fields;
        } catch (JsonParseException exception) {
            throw new IllegalArgumentException("Invalid JSON request.", exception);
        }
    }

    private String requireString(JsonObject fields, String name) {
        JsonElement value = fields.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IllegalArgumentException("Expected a nonblank string for " + name + ".");
        return value.getAsString();
    }

    private record CreationView(String code, String gameId) {}
}
