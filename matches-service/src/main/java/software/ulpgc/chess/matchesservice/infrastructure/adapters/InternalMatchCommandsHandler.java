package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.*;
import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.usecases.CreateMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.EnterMatchUseCase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

public final class InternalMatchCommandsHandler {
    static final String CREATION_PATH = "/internal/matches";
    static final String ENTRY_PATH = "/internal/matches/participants";
    private final byte[] authorization;
    private final CreateMatchUseCase createMatch;
    private final EnterMatchUseCase enterMatch;
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public InternalMatchCommandsHandler(String gatewayToken, CreateMatchUseCase createMatch) {
        this(gatewayToken, createMatch, null);
    }

    public InternalMatchCommandsHandler(String gatewayToken, CreateMatchUseCase createMatch, EnterMatchUseCase enterMatch) {
        if (gatewayToken == null || !gatewayToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The gateway token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + gatewayToken).getBytes(StandardCharsets.UTF_8);
        this.createMatch = Objects.requireNonNull(createMatch);
        this.enterMatch = enterMatch;
    }

    void create(Context context) throws IOException {
        JsonObject fields = readMatchCommand(context);
        if (fields == null) return;
        var confirmed = createMatch.execute(requireString(fields, "operationKey"), requireString(fields, "code"), readPlayer(fields));
        MatchesHttpResponse.sendJsonResponse(context, 201, new MatchReference(confirmed.code(), confirmed.gameId()));
    }

    boolean canEnterMatches() { return enterMatch != null; }

    void enter(Context context) throws IOException {
        JsonObject fields = readMatchCommand(context);
        if (fields == null) return;
        var room = enterMatch.execute(requireString(fields, "code"), readPlayer(fields));
        MatchesHttpResponse.sendJsonResponse(context, 200, new MatchReference(room.code(), room.game().id()));
    }

    private User readPlayer(JsonObject fields) {
        return new User(requireString(fields, "playerId"), requireString(fields, "name"));
    }

    private JsonObject readMatchCommand(Context context) throws IOException {
        String supplied = context.header("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.header("WWW-Authenticate", "Bearer realm=\"game-gateway\"");
            MatchesHttpResponse.sendError(context, 401, "Game gateway authentication required.");
            return null;
        }
        String contentType = context.header("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            MatchesHttpResponse.sendError(context, 415, "Expected application/json.");
            return null;
        }
        byte[] body = context.bodyInputStream().readNBytes(8193);
        if (body.length > 8192) {
            MatchesHttpResponse.sendError(context, 413, "Request too large.");
            return null;
        }
        return parseJsonRequest(body);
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

    private record MatchReference(String code, String gameId) {}
}
