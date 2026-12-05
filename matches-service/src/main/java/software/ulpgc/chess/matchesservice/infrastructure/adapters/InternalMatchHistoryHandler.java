package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.usecases.ListPlayerMatchesUseCase;

import java.util.Objects;

import static software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpResponse.UserView;

public final class InternalMatchHistoryHandler {
    static final String PATH = "/internal/players/{playerId}/matches";
    private final MatchGatewayAuthorization gateway;
    private final ListPlayerMatchesUseCase history;

    public InternalMatchHistoryHandler(String gatewayToken, ListPlayerMatchesUseCase history) {
        gateway = new MatchGatewayAuthorization(gatewayToken);
        this.history = Objects.requireNonNull(history);
    }

    void listPlayerMatches(Context context) {
        if (!gateway.authorize(context)) return;
        var matches = history.execute(context.pathParam("playerId"));
        MatchesHttpResponse.sendJsonResponse(context, 200, matches.stream().map(MatchHistoryView::from).toList());
    }

    private record MatchHistoryView(String code, String gameId, String createdAt, UserView white, UserView black) {
        static MatchHistoryView from(RecordedMatch match) {
            return new MatchHistoryView(match.code(), match.gameId(), match.createdAt().toString(),
                    UserView.from(match.white()), UserView.from(match.black()));
        }
    }
}
