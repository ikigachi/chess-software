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

import java.net.URI;
import java.nio.file.Path;

public class Main {
    private HttpPlayerService players;
    private HttpAccountServices accounts;
    private HttpMatchesService matches;
    private GameHttpServer server;
    private ConsulRegistration consul;

    public static void main(String[] args) {
        var service = new Main();
        try {
            service.start(args);
            Runtime.getRuntime().addShutdownHook(new Thread(service::stop));
        } catch (RuntimeException failure) {
            service.stop();
            throw failure;
        }
    }

    private void start(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8081;
        var database = new SqliteDatabase(Path.of(args.length > 1 ? args[1] : ".regalia/rooms.sqlite"));
        database.initialize();
        String bindAddress = args.length > 3 ? args[3] : "127.0.0.1";
        String coordinatorToken = System.getenv("REGALIA_MATCHES_TOKEN");
        connectServices(args, coordinatorToken);
        server = createServer(port, database, coordinatorToken);
        server.start(bindAddress);
        consul = ConsulRegistration.startIfConfigured("game-service", port);
        System.out.println("Game service: " + server.uri());
    }

    private void connectServices(String[] args, String coordinatorToken) {
        String gatewayToken = System.getenv("REGALIA_GAME_GATEWAY_TOKEN");
        String matchesOrigin = System.getenv("REGALIA_MATCHES_ORIGIN");
        if (matchesOrigin != null && (coordinatorToken == null || coordinatorToken.equals(gatewayToken)))
            throw new IllegalArgumentException("Match creation needs separate gateway and coordinator tokens.");

        players = new HttpPlayerService(URI.create(args.length > 2 ? args[2] : "http://127.0.0.1:8082"));
        accounts = new HttpAccountServices(URI.create(args.length > 4 ? args[4] : "http://127.0.0.1:8083"),
                URI.create(args.length > 5 ? args[5] : "http://127.0.0.1:8084"));
        if (matchesOrigin != null) matches = new HttpMatchesService(URI.create(matchesOrigin), gatewayToken);
    }

    private GameHttpServer createServer(int port, SqliteDatabase database, String coordinatorToken) {
        var repository = new SqliteRoomRepository(database);
        var localRooms = new GetRoomUseCase(repository);
        var gameQuery = matches == null ? localRooms : new GetRoomUseCase(repository, matches, repository);
        var enterRoom = new EnterRoomUseCase(localRooms, new JoinRoomUseCase(repository, repository));
        var createOnce = new CreateRoomOnceUseCase(repository);
        var accountAccess = new AccountAccessUseCases(accounts, accounts);
        var sessions = createBrowserSessions(database, accountAccess);
        var codec = new RoomJsonCodec();

        var rooms = new RoomApiHandler(gameQuery, enterRoom, sessions, codec, matches);
        var games = new GameApiHandler(new CreateRoomUseCase(repository), createOnce, gameQuery,
                new MoveUseCase(repository), sessions, codec, matches, createStockfishDuels(repository));
        var profiles = new PlayerProfileApiHandler(new PlayerProfileUseCases(players, players, players), sessions, codec);
        var browserAccounts = new BrowserAccountApiHandler(accountAccess, sessions);
        var history = matches == null ? null : new MatchHistoryApiHandler(matches, sessions, codec);

        var coordinator = coordinatorToken == null ? null : new CoordinatorRequests(coordinatorToken, codec);
        var roomCommands = coordinator == null ? null
                : new InternalRoomCommandsHandler(coordinator, createOnce, codec, enterRoom, repository);
        var gameCommands = coordinator == null ? null
                : new InternalGameCommandsHandler(coordinator, codec, repository,
                        new SqliteGameCreationStore(database), repository, roomCommands);
        return new GameHttpServer(port, rooms, games, profiles, browserAccounts, roomCommands, gameCommands, history);
    }

    private BrowserSessions createBrowserSessions(SqliteDatabase database, AccountAccessUseCases accountAccess) {
        String sessionKey = System.getenv("REGALIA_BROWSER_SESSION_KEY");
        if (sessionKey == null || sessionKey.isBlank()) return new BrowserSessions(players, accountAccess);
        return new BrowserSessions(players, accountAccess, database, sessionKey);
    }

    private StockfishDuelUseCases createStockfishDuels(SqliteRoomRepository repository) {
        String stockfishPath = System.getenv("REGALIA_STOCKFISH_PATH");
        if (stockfishPath == null || stockfishPath.isBlank()) return null;
        return new StockfishDuelUseCases(repository, repository, new StockfishEngine(Path.of(stockfishPath)));
    }

    private void stop() {
        if (consul != null) consul.close();
        if (server != null) server.close();
        if (players != null) players.close();
        if (accounts != null) accounts.close();
        if (matches != null) matches.close();
    }
}
