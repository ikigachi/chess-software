package software.ulpgc.chess.matchesservice;

import software.ulpgc.chess.matchesservice.application.usecases.CreateMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.GetMatchUseCase;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.*;

import java.net.URI;
import java.nio.file.Path;

public final class Main {
    public static void main(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8085;
        URI gameOrigin = URI.create(args.length > 1 ? args[1] : "http://127.0.0.1:8081");
        String gatewayToken = System.getenv("REGALIA_GAME_GATEWAY_TOKEN");
        String coordinatorToken = System.getenv("REGALIA_MATCHES_TOKEN");
        if (gatewayToken != null && gatewayToken.equals(coordinatorToken))
            throw new IllegalArgumentException("Match creation needs separate gateway and coordinator tokens.");
        var games = new HttpGameReader(gameOrigin);
        HttpGameCreator creator;
        try {
            creator = gatewayToken == null ? null : new HttpGameCreator(gameOrigin, coordinatorToken);
        } catch (RuntimeException exception) {
            games.close();
            throw exception;
        }
        try {
            var creation = creator == null ? null : createHandler(args, gatewayToken, creator);
            var server = new MatchesHttpServer(port, new GetMatchUseCase(games), creation);
            try {
                server.start(args.length > 2 ? args[2] : "127.0.0.1");
            } catch (RuntimeException exception) {
                server.close();
                throw exception;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                games.close();
                if (creator != null) creator.close();
            }));
            System.out.println("Matches service: " + server.uri());
        } catch (RuntimeException exception) {
            games.close();
            if (creator != null) creator.close();
            throw exception;
        }
    }

    private static InternalMatchCreationApiHandler createHandler(String[] args, String gatewayToken, HttpGameCreator creator) {
        var creations = new SqliteMatchCreationStore(Path.of(args.length > 3 ? args[3] : ".regalia/matches.sqlite"));
        var handler = new InternalMatchCreationApiHandler(gatewayToken, new CreateMatchUseCase(creations, creator));
        creations.initializeSchema();
        return handler;
    }
}
