package software.ulpgc.chess.gameservice.infrastructure.http;

import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

public final class HttpRequests {
    private static final int MAX_JSON_BYTES = 8192;

    private HttpRequests() {}

    public static String readJsonBody(Context context, Function<String, String> serializeError) throws IOException {
        String contentType = context.header("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            HttpResponses.json(context, 415, serializeError.apply("Expected application/json."));
            return null;
        }
        byte[] body = context.bodyInputStream().readNBytes(MAX_JSON_BYTES + 1);
        if (body.length > MAX_JSON_BYTES) {
            HttpResponses.json(context, 413, serializeError.apply(ApiMessages.REQUEST_TOO_LARGE));
            return null;
        }
        return new String(body, StandardCharsets.UTF_8);
    }
}
