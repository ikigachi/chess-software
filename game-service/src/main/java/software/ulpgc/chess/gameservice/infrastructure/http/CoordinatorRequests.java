package software.ulpgc.chess.gameservice.infrastructure.http;

import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

public final class CoordinatorRequests {
    private final byte[] authorization;
    private final RoomJsonCodec codec;

    public CoordinatorRequests(String token, RoomJsonCodec codec) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The coordinator token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        this.codec = Objects.requireNonNull(codec);
    }

    public boolean authorize(Context context) {
        String supplied = context.header("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.header("WWW-Authenticate", "Bearer realm=\"match-coordinator\"");
            error(context, 401, "Coordinator authentication required.");
            return false;
        }
        return true;
    }

    public String readJson(Context context) throws IOException {
        if (!authorize(context)) return null;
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
        return new String(body, StandardCharsets.UTF_8);
    }

    public static String requireGameUuid(String gameId) {
        if (!gameId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Use a lowercase UUID for gameId.");
        return gameId;
    }

    public void error(Context context, int status, String message) {
        HttpResponses.json(context, status, codec.error(message, null));
    }
}
