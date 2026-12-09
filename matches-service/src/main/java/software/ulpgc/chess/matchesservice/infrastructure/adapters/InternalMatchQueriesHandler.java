package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.MatchCatalogReader;
import software.ulpgc.chess.matchesservice.application.usecases.ListPlayerMatchesUseCase;

import java.util.Objects;

import static software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpResponse.UserView;

public final class InternalMatchQueriesHandler {
    static final String HISTORY_PATH = "/internal/players/{playerId}/matches";
    static final String CATALOG_PATH = "/internal/match-catalog/{code}";
    private final MatchGatewayAuthorization gateway;
    private final ListPlayerMatchesUseCase history;
    private final MatchCatalogReader catalog;

    public InternalMatchQueriesHandler(String gatewayToken, ListPlayerMatchesUseCase history, MatchCatalogReader catalog) {
        gateway = new MatchGatewayAuthorization(gatewayToken);
        this.history = Objects.requireNonNull(history);
        this.catalog = Objects.requireNonNull(catalog);
    }

    void listPlayerMatches(Context context) {
        if (!gateway.authorize(context)) return;
        var matches = history.execute(context.pathParam("playerId"));
        MatchesHttpResponse.sendJsonResponse(context, 200, matches.stream().map(RecordedMatchView::from).toList());
    }

    void readRecordedMatch(Context context) {
        if (!gateway.authorize(context)) return;
        String code = context.pathParam("code");
        if (!code.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Enter a canonical room code.");
        var match = catalog.findByCode(code);
        if (match.isEmpty()) {
            MatchesHttpResponse.sendError(context, 404, "Match not found in the catalog.");
            return;
        }
        MatchesHttpResponse.sendJsonResponse(context, 200, RecordedMatchView.from(match.orElseThrow()));
    }

    private record RecordedMatchView(String code, String gameId, String createdAt, UserView white, UserView black) {
        static RecordedMatchView from(RecordedMatch match) {
            return new RecordedMatchView(match.code(), match.gameId(), match.createdAt().toString(),
                    UserView.from(match.white()), UserView.from(match.black()));
        }
    }
}
