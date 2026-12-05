package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;

final class MatchesHttpResponse {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private MatchesHttpResponse() {}

    static void sendError(Context context, int status, String message) {
        sendJsonResponse(context, status, new ErrorView(message));
    }

    static void sendJsonResponse(Context context, int status, Object value) {
        context.status(status).contentType("application/json; charset=UTF-8");
        context.header("Cache-Control", "no-store");
        context.header("X-Content-Type-Options", "nosniff");
        context.result(GSON.toJson(value));
    }

    private record ErrorView(String message) {}

    record UserView(String id, String name) {
        static UserView from(User user) {
            return user == null ? null : new UserView(user.id(), user.name());
        }
    }
}
