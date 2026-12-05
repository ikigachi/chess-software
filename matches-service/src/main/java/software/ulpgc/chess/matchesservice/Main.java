package software.ulpgc.chess.matchesservice;

import software.ulpgc.chess.matchesservice.application.usecases.CreateMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.EnterMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.GetMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.ListPlayerMatchesUseCase;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.*;

import java.net.URI;
import java.nio.file.Path;

public final class Main {
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--import-rooms")) {
            importRooms(args);
            return;
        }
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8085;
        URI gameOrigin = URI.create(args.length > 1 ? args[1] : "http://127.0.0.1:8081");
        String gatewayToken = System.getenv("REGALIA_GAME_GATEWAY_TOKEN");
        String coordinatorToken = System.getenv("REGALIA_MATCHES_TOKEN");
        if (gatewayToken != null && gatewayToken.equals(coordinatorToken))
            throw new IllegalArgumentException("Match creation needs separate gateway and coordinator tokens.");
        var games = new HttpGameReader(gameOrigin);
        HttpGameCommands commands;
        try {
            commands = gatewayToken == null ? null : new HttpGameCommands(gameOrigin, coordinatorToken);
        } catch (RuntimeException exception) {
            games.close();
            throw exception;
        }
        try {
            Path database = Path.of(args.length > 3 ? args[3] : ".regalia/matches.sqlite");
            var creations = new SqliteMatchCreationStore(database);
            creations.initializeSchema();
            var catalog = new SqliteMatchCatalog(database);
            var handler = commands == null ? null : new InternalMatchCommandsHandler(gatewayToken,
                    new CreateMatchUseCase(creations, commands), new EnterMatchUseCase(commands, catalog));
            var history = gatewayToken == null ? null : new InternalMatchHistoryHandler(gatewayToken,
                    new ListPlayerMatchesUseCase(catalog));
            var server = new MatchesHttpServer(port, new GetMatchUseCase(games, catalog), handler, history);
            try {
                server.start(args.length > 2 ? args[2] : "127.0.0.1");
            } catch (RuntimeException exception) {
                server.close();
                throw exception;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                games.close();
                if (commands != null) commands.close();
            }));
            System.out.println("Matches service: " + server.uri());
        } catch (RuntimeException exception) {
            games.close();
            if (commands != null) commands.close();
            throw exception;
        }
    }

    private static void importRooms(String[] args) {
        if (args.length != 3)
            throw new IllegalArgumentException("Usage: --import-rooms <room-snapshot.sqlite> <matches.sqlite>");
        int imported = new SqliteMatchCatalogImporter().importRooms(Path.of(args[1]), Path.of(args[2]));
        System.out.println("New match records imported: " + imported);
    }
}
