package software.ulpgc.chess.gameservice;

import software.ulpgc.chess.consuldiscovery.ConsulRegistration;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.adapters.StockfishEngine;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpAccountServices;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpMatchesService;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpPlayerService;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteGameCreationStore;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.*;
import software.ulpgc.chess.gameservice.infrastructure.http.CoordinatorRequests;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.nio.file.Path;
import java.net.URI;

public class Main {
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8081;
        SqliteDatabase database = new SqliteDatabase(Path.of(args.length > 1 ? args[1] : ".regalia/rooms.sqlite"));
        database.initialize();
        var repository = new SqliteRoomRepository(database);
        GetRoomUseCase get = new GetRoomUseCase(repository);
        EnterRoomUseCase enter = new EnterRoomUseCase(get, new JoinRoomUseCase(repository, repository));
        RoomJsonCodec codec = new RoomJsonCodec();
        CreateRoomUseCase create = new CreateRoomUseCase(repository);
        MoveUseCase move = new MoveUseCase(repository);
        String coordinatorToken = System.getenv("REGALIA_MATCHES_TOKEN");
        String gatewayToken = System.getenv("REGALIA_GAME_GATEWAY_TOKEN");
        String matchesOrigin = System.getenv("REGALIA_MATCHES_ORIGIN");
        if (matchesOrigin != null && (coordinatorToken == null || coordinatorToken.equals(gatewayToken)))
            throw new IllegalArgumentException("Match creation needs separate gateway and coordinator tokens.");
        HttpPlayerService players = new HttpPlayerService(URI.create(args.length > 2 ? args[2] : "http://127.0.0.1:8082"));
        var accountServices = new HttpAccountServices(URI.create(args.length > 4 ? args[4] : "http://127.0.0.1:8083"),
                URI.create(args.length > 5 ? args[5] : "http://127.0.0.1:8084"));
        HttpMatchesService matches;
        try {
            matches = matchesOrigin == null ? null : new HttpMatchesService(URI.create(matchesOrigin), gatewayToken);
        } catch (Exception exception) {
            players.close();
            accountServices.close();
            throw exception;
        }
        try {
            var accountAccess = new AccountAccessUseCases(accountServices, accountServices);
            String sessionKey = System.getenv("REGALIA_BROWSER_SESSION_KEY");
            BrowserSessions sessions = sessionKey == null || sessionKey.isBlank()
                    ? new BrowserSessions(players, accountAccess)
                    : new BrowserSessions(players, accountAccess, database, sessionKey);
            var gameQuery = matches == null ? get : new GetRoomUseCase(repository, matches, repository);
            RoomApiHandler api = new RoomApiHandler(gameQuery, enter, sessions, codec, matches);
            var profiles = new PlayerProfileApiHandler(new PlayerProfileUseCases(players, players, players), sessions, codec);
            var createOnce = new CreateRoomOnceUseCase(repository);
            var coordinator = coordinatorToken == null ? null : new CoordinatorRequests(coordinatorToken, codec);
            var roomCommands = coordinator == null ? null
                    : new InternalRoomCommandsHandler(coordinator, createOnce, codec, enter, repository);
            var gameCommands = coordinator == null ? null
                    : new InternalGameCommandsHandler(coordinator, codec, repository, new SqliteGameCreationStore(database),
                    repository, roomCommands);
            var history = matches == null ? null : new MatchHistoryApiHandler(matches, sessions, codec);
            String stockfishPath = System.getenv("REGALIA_STOCKFISH_PATH");
            var duels = stockfishPath == null || stockfishPath.isBlank() ? null
                    : new StockfishDuelUseCases(repository, repository, new StockfishEngine(Path.of(stockfishPath)));
            GameHttpServer server = new GameHttpServer(port, api,
                    new GameApiHandler(create, createOnce, gameQuery, move, sessions, codec, matches, duels), profiles,
                    new BrowserAccountApiHandler(accountAccess, sessions), roomCommands, gameCommands, history);
            ConsulRegistration consul;
            try {
                server.start(args.length > 3 ? args[3] : "127.0.0.1");
                consul = ConsulRegistration.startIfConfigured("game-service", port);
            } catch (Exception exception) {
                server.close();
                throw exception;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                if (consul != null) consul.close();
                server.close();
                players.close();
                accountServices.close();
                if (matches != null) matches.close();
            }));
            System.out.println("Game service: " + server.uri());
        } catch (Exception exception) {
            players.close();
            accountServices.close();
            if (matches != null) matches.close();
            throw exception;
        }
    }
}
