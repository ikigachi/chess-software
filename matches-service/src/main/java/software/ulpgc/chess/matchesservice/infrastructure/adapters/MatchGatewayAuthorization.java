package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import io.javalin.http.Context;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

final class MatchGatewayAuthorization {
    private final byte[] authorization;

    MatchGatewayAuthorization(String gatewayToken) {
        if (gatewayToken == null || !gatewayToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The gateway token must contain 32-128 URL-safe characters.");
        authorization = ("Bearer " + gatewayToken).getBytes(StandardCharsets.UTF_8);
    }

    boolean authorize(Context context) {
        String supplied = context.header("Authorization");
        if (supplied != null && MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8)))
            return true;
        context.header("WWW-Authenticate", "Bearer realm=\"game-gateway\"");
        MatchesHttpResponse.sendError(context, 401, "Game gateway authentication required.");
        return false;
    }
}
