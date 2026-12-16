package software.ulpgc.chess.gameservice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.javalin.Javalin;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.domain.model.GameCreation;
import software.ulpgc.chess.gameservice.application.ports.BlackSeatWriter;
import software.ulpgc.chess.gameservice.application.ports.ChessEngine;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.ports.MatchCreator;
import software.ulpgc.chess.gameservice.application.ports.MatchRoomEntry;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationStore;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpMatchesService;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpPlayerService;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.InMemoryRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteGameCreationStore;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.*;
import software.ulpgc.chess.gameservice.infrastructure.http.*;
import software.ulpgc.chess.playerservice.application.usecases.ResolvePlayerUseCase;
import software.ulpgc.chess.playerservice.application.usecases.RenamePlayerUseCase;
import software.ulpgc.chess.playerservice.infrastructure.adapters.InMemoryPlayerRepository;
import software.ulpgc.chess.playerservice.infrastructure.adapters.PlayerApiHandler;
import software.ulpgc.chess.playerservice.infrastructure.adapters.PlayerHttpServer;
import software.ulpgc.chess.playerservice.infrastructure.adapters.SqlitePlayerDatabase;
import software.ulpgc.chess.playerservice.infrastructure.adapters.SqlitePlayerRepository;
import software.ulpgc.chess.playerservice.application.ports.PlayerRepository;

import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Clock;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GameHttpIntegrationTest {
    private GameHttpServer server;
    private PlayerHttpServer playerServer;
    private HttpPlayerService playerIdentity;
    private GetRoomUseCase rooms;
    private final HttpClient white = browser();
    private final HttpClient black = browser();

    @BeforeEach void start() throws Exception {
        start(new InMemoryRoomRepository());
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(R repository) throws Exception {
        start(repository, Clock.systemUTC());
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(R repository, Clock clock) throws Exception {
        start(repository, clock, null);
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(
            R repository, Clock clock, MatchCreator matches) throws Exception {
        start(repository, clock, matches, null);
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(
            R repository, Clock clock, MatchCreator matches, ChessEngine engine) throws Exception {
        start(repository, clock, matches, engine, new GetRoomUseCase(repository));
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(
            R repository, Clock clock, MatchCreator matches, ChessEngine engine, GetRoomUseCase gameQuery) throws Exception {
        start(repository, clock, matches, engine, gameQuery, null);
    }

    private <R extends RoomRepository & RoomCreationStore & GameHistoryWriter & BlackSeatWriter> void start(
            R repository, Clock clock, MatchCreator matches, ChessEngine engine, GetRoomUseCase gameQuery,
            MatchRoomEntry matchEntry) throws Exception {
        playerServer = createPlayerHttpServer(0);
        playerServer.start();
        playerIdentity = new HttpPlayerService(playerServer.uri());
        var accountServices = new GuestAccountServices();
        var accountAccess = new AccountAccessUseCases(accountServices, accountServices);
        BrowserSessions sessions = new BrowserSessions(playerIdentity, accountAccess, clock);
        rooms = new GetRoomUseCase(repository);
        RoomApiHandler api = new RoomApiHandler(gameQuery, new EnterRoomUseCase(rooms, new JoinRoomUseCase(repository, repository)),
                sessions, new RoomJsonCodec(), matchEntry);
        var duels = engine == null ? null : new StockfishDuelUseCases(repository, repository, engine);
        server = new GameHttpServer(0, api,
                new GameApiHandler(new CreateRoomUseCase(repository), new CreateRoomOnceUseCase(repository), gameQuery,
                        new MoveUseCase(repository), sessions, new RoomJsonCodec(), matches, duels),
                new PlayerProfileApiHandler(new PlayerProfileUseCases(playerIdentity, playerIdentity), sessions, new RoomJsonCodec()),
                new BrowserAccountApiHandler(accountAccess, sessions));
        server.start();
    }

    private PlayerHttpServer createPlayerHttpServer(int port) {
        return createPlayerHttpServer(port, new InMemoryPlayerRepository());
    }

    private PlayerHttpServer createPlayerHttpServer(int port, PlayerRepository repository) {
        var resolve = new ResolvePlayerUseCase(repository);
        return new PlayerHttpServer(port, new PlayerApiHandler(resolve, new RenamePlayerUseCase(resolve, repository)));
    }

    @AfterEach void stop() {
        if (server != null) server.close();
        if (playerIdentity != null) playerIdentity.close();
        if (playerServer != null) playerServer.close();
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(server.uri().resolve(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void delayedCoordinatedCreationDoesNotReplaceANewerRoomSelection() throws Exception {
        stop();
        var repository = new InMemoryRoomRepository();
        var called = new CountDownLatch(1);
        var confirm = new CompletableFuture<Void>();
        start(repository, Clock.systemUTC(), (key, code, creator) -> {
            called.countDown();
            confirm.join();
            return new CreateRoomOnceUseCase(repository).execute(key, code, creator).game().id();
        });
        String token = token(white);
        String json = """
                {"token":"%s","name":"Waiting Alice","operationKey":"creation-1","code":"LATE01"}
                """.formatted(token);
        var pendingCreation = white.sendAsync(HttpRequest.newBuilder(server.uri().resolve("/games"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
        try {
            assertTrue(called.await(5, TimeUnit.SECONDS));
            var otherCreation = white.sendAsync(gameCreationRequest(token, "Current Alice"),
                    HttpResponse.BodyHandlers.ofString()).get(5, TimeUnit.SECONDS);
            assertEquals(201, otherCreation.statusCode());
            String selected = data(otherCreation).getAsJsonObject("room").get("code").getAsString();
            confirm.complete(null);

            assertEquals(503, pendingCreation.get(5, TimeUnit.SECONDS).statusCode());
            assertEquals(selected, data(get(white, "/api/state")).getAsJsonObject("room").get("code").getAsString());
            assertEquals(200, get(white, "/games/LATE01").statusCode());
        } finally {
            confirm.complete(null);
        }
    }

    @Test void stockfishDuelSavesBothMovesAfterTheEngineRecovers() throws Exception {
        stop();
        var enginePosition = new AtomicReference<Game>();
        start(new InMemoryRoomRepository(), Clock.systemUTC(), null, game -> {
            if (enginePosition.getAndSet(game) == null) throw new IllegalStateException("Engine unavailable");
            return Optional.of(new Move(Square.at("e7"), Square.at("e5")));
        });
        String path = "/api/stockfish/games/DUEL01";
        String whiteToken = token(white);
        String blackToken = token(black);
        var create = HttpRequest.newBuilder(server.uri().resolve(path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"Alice\",\"token\":\"%s\"}".formatted(whiteToken))).build();
        var created = white.send(create, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, created.statusCode());
        assertEquals("Stockfish", data(created).getAsJsonObject("room").getAsJsonObject("black").get("name").getAsString());
        assertEquals(400, joinRoom(black, blackToken, "DUEL01", "Outsider").statusCode());
        assertEquals(400, move(black, "DUEL01", blackToken, "e2", "e4").statusCode());
        assertNull(enginePosition.get());
        assertEquals(503, move(white, "DUEL01", whiteToken, "e2", "e4").statusCode());
        assertTrue(rooms.execute("DUEL01").game().moves().isEmpty());
        var turn = move(white, "DUEL01", whiteToken, "e2", "e4");
        assertEquals(200, turn.statusCode());
        JsonObject turnData = data(turn);
        assertEquals(data(created).get("id"), turnData.get("id"));
        JsonObject room = turnData.getAsJsonObject("room");
        assertEquals("DUEL01", room.get("code").getAsString());
        assertEquals("Alice", room.getAsJsonObject("white").get("name").getAsString());
        assertEquals("Stockfish", room.getAsJsonObject("black").get("name").getAsString());
        assertEquals(2, room.getAsJsonArray("moves").size());
        assertEquals(List.of(new Move(Square.at("e2"), Square.at("e4"))), enginePosition.get().moves());
        var resumed = white.send(create, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, resumed.statusCode());
        assertEquals(2, data(resumed).getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals(Piece.BlackPawn, rooms.execute("DUEL01").game().pieceAt(Square.at("e5")));
        assertEquals(Color.White, rooms.execute("DUEL01").game().turn());
    }

    @Test void readsAStandaloneGameUsingTheCatalogCodeAndRecordedNames(@TempDir Path directory) throws Exception {
        String gatewayToken = "test-gateway-secret-0123456789abcdef";
        String gameId = "9c9363bd-5528-468a-8fdc-6318af3c3603";
        String match = """
                {"code":"CATALOG1","gameId":"%s","createdAt":"2025-01-02T03:04:05Z",
                 "white":{"id":"white-player","name":"Recorded Alice"},"black":null}
                """.formatted(gameId);
        var database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        var repository = new SqliteRoomRepository(database);
        new SqliteGameCreationStore(database).createOnce(new GameCreation("op-1", gameId, "white-player"));
        var catalogResponse = new AtomicReference<>(match);
        var catalog = Javalin.create(config -> config.routes.get("/internal/match-catalog/{code}", context -> {
            assertEquals("Bearer " + gatewayToken, context.header("Authorization"));
            if ("CATALOG1".equals(context.pathParam("code")))
                context.contentType("application/json").result(catalogResponse.get());
            else context.status(404);
        })).start("127.0.0.1", 0);
        try (var matches = new HttpMatchesService(URI.create("http://127.0.0.1:" + catalog.port()), gatewayToken)) {
            stop();
            start(repository, Clock.systemUTC(), matches, null, new GetRoomUseCase(repository, matches, repository));
            var response = get(white, "/games/catalog1");
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
            var result = data(response);
            assertEquals(gameId, result.get("id").getAsString());
            var room = result.getAsJsonObject("room");
            assertEquals("CATALOG1", room.get("code").getAsString());
            assertEquals("Recorded Alice", room.getAsJsonObject("white").get("name").getAsString());
            assertTrue(room.get("black").isJsonNull());
            assertTrue(repository.findByCode("CATALOG1").isEmpty());
            assertEquals(404, get(white, "/games/MISSING").statusCode());
            catalogResponse.set(match.replace("white-player", "different-player"));
            assertEquals(503, get(white, "/games/CATALOG1").statusCode());
        } finally {
            catalog.stop();
        }
    }

    @Test void entersViewsAndPlaysByCatalogUuidWithoutALocalRoom(@TempDir Path directory) throws Exception {
        stop();
        String code = "CATALOG1";
        String gameId = "9c9363bd-5528-468a-8fdc-6318af3c3603";
        var database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        var repository = new SqliteRoomRepository(database);
        var recordedMatch = new AtomicReference<RecordedMatch>();
        var gameQuery = new GetRoomUseCase(repository, requestedCode ->
                Optional.ofNullable(recordedMatch.get()).filter(match -> match.code().equals(requestedCode)), repository);
        start(repository, Clock.systemUTC(), null, null, gameQuery, (requestedCode, player) -> {
            assertEquals(code, requestedCode);
            assertTrue(recordedMatch.get().hasPlayer(player));
            return gameId;
        });

        var whiteSession = data(get(white, "/api/state"));
        var blackSession = data(get(black, "/api/state"));
        var whitePlayer = new User(whiteSession.getAsJsonObject("viewer").get("id").getAsString(), "Recorded Alice");
        var blackPlayer = new User(blackSession.getAsJsonObject("viewer").get("id").getAsString(), "Recorded Bob");
        new SqliteGameCreationStore(database).createOnce(new GameCreation("op-1", gameId, whitePlayer.id()));
        try (var connection = database.openConnection();
             var update = connection.prepareStatement("UPDATE game_seats SET black_id = ? WHERE game_id = ?")) {
            update.setString(1, blackPlayer.id());
            update.setString(2, gameId);
            assertEquals(1, update.executeUpdate());
        }

        String whiteToken = whiteSession.get("token").getAsString();
        recordedMatch.set(new RecordedMatch(code, gameId, whitePlayer, new User("other", "Other"), Instant.EPOCH));
        assertEquals(503, move(white, code, whiteToken, "e2", "e4").statusCode());
        assertEquals(503, joinRoom(white, whiteToken, code, "Alice").statusCode());
        assertTrue(repository.findByGameId(gameId).orElseThrow().game().moves().isEmpty());
        assertTrue(data(get(white, "/api/state")).get("room").isJsonNull());

        recordedMatch.set(new RecordedMatch(code, gameId, whitePlayer, blackPlayer, Instant.EPOCH));
        var joined = joinRoom(white, whiteToken, code, "Alice");
        assertEquals(200, joined.statusCode(), joined.body());
        assertEquals(data(joined).get("room"), data(get(white, "/api/state")).get("room"));
        var played = move(white, code, whiteToken, "e2", "e4");
        assertEquals(200, played.statusCode(), played.body());
        assertEquals(gameId, data(played).get("id").getAsString());
        assertEquals("Recorded Alice", data(played).getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
        var reply = move(black, code, blackSession.get("token").getAsString(), "e7", "e5");
        assertEquals(200, reply.statusCode(), reply.body());
        assertEquals(2, repository.findByGameId(gameId).orElseThrow().game().moves().size());
        assertTrue(repository.findByCode(code).isEmpty());
        assertEquals(data(reply).get("room"), data(get(white, "/api/state")).get("room"));
    }

    private JsonObject data(HttpResponse<String> response) {
        String contentType = response.headers().firstValue("Content-Type").orElseThrow();
        assertEquals("application/json;charset=utf-8", contentType.replace(" ", "").toLowerCase(java.util.Locale.ROOT));
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private String token(HttpClient client) throws Exception {
        return data(get(client, "/api/state")).get("token").getAsString();
    }

    private HttpResponse<String> stopViewingRoom(HttpClient client, String token) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("token", token);
        return client.send(HttpRequest.newBuilder(server.uri().resolve("/api/rooms/view"))
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString(request.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> move(HttpClient client, String code, String token, String from, String to) throws Exception {
        return putGame(client, code, Map.of("token", token, "from", from, "to", to));
    }

    private HttpResponse<String> postGame(HttpClient client, String json) throws Exception {
        return client.send(gameCreationRequest(json), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest gameCreationRequest(String json) {
        return HttpRequest.newBuilder(server.uri().resolve("/games"))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
    }

    private HttpResponse<String> createGame(HttpClient client, String token, String name) throws Exception {
        return client.send(gameCreationRequest(token, name), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest gameCreationRequest(String token, String name) {
        JsonObject request = new JsonObject();
        request.addProperty("name", name);
        request.addProperty("token", token);
        return gameCreationRequest(request.toString());
    }

    private HttpResponse<String> joinRoom(HttpClient client, String token, String code, String name) throws Exception {
        return client.send(roomEntryRequest(token, code, name), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest roomEntryRequest(String token, String code, String name) {
        JsonObject request = new JsonObject();
        Map.of("token", token, "code", code, "name", name).forEach(request::addProperty);
        return HttpRequest.newBuilder(server.uri().resolve("/api/rooms/participants"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build();
    }

    private HttpResponse<String> createGameOnce(HttpClient client, String token, String key, String code, String name) throws Exception {
        JsonObject request = new JsonObject();
        Map.of("token", token, "operationKey", key, "name", name).forEach(request::addProperty);
        request.addProperty("code", code);
        return postGame(client, request.toString());
    }

    private HttpResponse<String> putGame(HttpClient client, String code, Map<String, String> fields) throws Exception {
        JsonObject request = new JsonObject();
        fields.forEach(request::addProperty);
        return putGame(client, server.uri().resolve("/games/" + code), request.toString());
    }

    private HttpResponse<String> putGame(HttpClient client, URI uri, String json) throws Exception {
        return client.send(HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> updatePlayerProfile(HttpClient client, String token, String name) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("token", token);
        request.addProperty("name", name);
        return sendProfileUpdateJson(client, request.toString());
    }

    private HttpResponse<String> sendProfileUpdateJson(HttpClient client, String json) throws Exception {
        return client.send(HttpRequest.newBuilder(server.uri().resolve("/api/profile"))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private String readBrowserSessionCredential(HttpClient client) {
        var cookies = assertInstanceOf(CookieManager.class, client.cookieHandler().orElseThrow()).getCookieStore().getCookies();
        return cookies.stream().filter(cookie -> cookie.getName().equals("regalia"))
                .findFirst().orElseThrow().getValue();
    }

    @Test void updatesTheSessionProfileAndPersistsItWithoutChangingTheSavedGame(@TempDir Path directory) throws Exception {
        int port = playerServer.uri().getPort();
        playerServer.close();
        var database = new SqlitePlayerDatabase(directory.resolve("players.sqlite"));
        database.initializeSchema();
        playerServer = createPlayerHttpServer(port, new SqlitePlayerRepository(database));
        playerServer.start();
        String whiteToken = token(white);
        String blackToken = token(black);
        String code = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e4")).statusCode());
        var before = data(get(white, "/api/state"));
        Room saved = rooms.execute(code);

        var response = updatePlayerProfile(white, whiteToken, " Renamed ");

        assertEquals(200, response.statusCode());
        var updated = data(response);
        assertEquals("Renamed", updated.getAsJsonObject("profile").get("name").getAsString());
        assertEquals(saved.white().id(), updated.getAsJsonObject("profile").get("id").getAsString());
        assertEquals(whiteToken, updated.get("token").getAsString());
        assertFalse(response.body().contains(readBrowserSessionCredential(white)));
        var current = data(get(white, "/api/state"));
        assertEquals(updated.get("profile"), current.get("viewer"));
        assertEquals(before.get("room"), current.get("room"));
        assertEquals(before.get("pieces"), current.get("pieces"));
        assertSame(saved, rooms.execute(code));
        assertEquals("Guest", data(get(black, "/api/profile")).getAsJsonObject("profile").get("name").getAsString());

        playerServer.close();
        var restarted = new SqlitePlayerDatabase(directory.resolve("players.sqlite"));
        restarted.initializeSchema();
        playerServer = createPlayerHttpServer(port, new SqlitePlayerRepository(restarted));
        playerServer.start();

        assertEquals(updated, data(get(white, "/api/profile")));
        assertEquals(new User(saved.white().id(), "Renamed"), new SqlitePlayerRepository(restarted).findById(saved.white().id()).orElseThrow());
        assertSame(saved, rooms.execute(code));
    }

    @Test void rejectsInvalidProfileUpdatesAndIgnoresClaimedPlayerIdentities() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        assertEquals(200, updatePlayerProfile(white, whiteToken, "Alice").statusCode());
        assertEquals(200, updatePlayerProfile(black, blackToken, "Bob").statusCode());
        var original = data(get(white, "/api/state"));
        var otherProfile = data(get(black, "/api/profile"));
        assertEquals(403, updatePlayerProfile(white, "wrong", " ").statusCode());
        assertEquals(403, sendProfileUpdateJson(white, "{}").statusCode());
        for (String invalid : List.of("{", "[]", "null", "{} {}", "{\"name\":23}",
                "{\"token\":\"" + whiteToken + "\"}")) {
            var response = sendProfileUpdateJson(white, invalid);
            assertEquals(400, response.statusCode(), invalid);
            assertEquals(whiteToken, data(response).get("token").getAsString());
        }
        assertEquals(400, updatePlayerProfile(white, whiteToken, "x".repeat(41)).statusCode());
        var wrongType = white.send(HttpRequest.newBuilder(server.uri().resolve("/api/profile"))
                .header("Content-Type", "text/plain").PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(415, wrongType.statusCode());
        assertEquals(whiteToken, data(wrongType).get("token").getAsString());
        var oversized = sendProfileUpdateJson(white, "x".repeat(8193));
        assertEquals(413, oversized.statusCode());
        assertEquals(whiteToken, data(oversized).get("token").getAsString());
        assertEquals(original, data(get(white, "/api/state")));
        assertEquals(otherProfile, data(get(black, "/api/profile")));

        JsonObject claimedIdentity = new JsonObject();
        claimedIdentity.addProperty("token", whiteToken);
        claimedIdentity.addProperty("name", "Only Alice changes");
        claimedIdentity.addProperty("id", otherProfile.getAsJsonObject("profile").get("id").getAsString());
        claimedIdentity.addProperty("credential", readBrowserSessionCredential(black));
        assertEquals(200, sendProfileUpdateJson(white, claimedIdentity.toString()).statusCode());
        assertEquals("Only Alice changes", data(get(white, "/api/profile")).getAsJsonObject("profile").get("name").getAsString());
        assertEquals(otherProfile, data(get(black, "/api/profile")));
        var wrongMethod = white.send(HttpRequest.newBuilder(server.uri().resolve("/api/profile"))
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, wrongMethod.statusCode());
        assertEquals("GET, PUT", wrongMethod.headers().firstValue("Allow").orElseThrow());
    }

    @Test void missingAndExpiredProfileSessionsAreRejectedWithoutIssuingCookies() throws Exception {
        stop();
        AtomicLong elapsed = new AtomicLong();
        InstantSource time = () -> Instant.ofEpochMilli(elapsed.get());
        start(new InMemoryRoomRepository(), time.withZone(ZoneOffset.UTC));
        for (var response : List.of(get(white, "/api/profile"), updatePlayerProfile(white, "wrong", "Alice"))) {
            assertEquals(401, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            assertTrue(data(response).get("token").isJsonNull());
        }
        String oldToken = token(white);
        assertEquals(200, updatePlayerProfile(white, oldToken, "Alice").statusCode());
        elapsed.set(8 * 60 * 60 * 1000L + 1);
        assertEquals(401, get(white, "/api/profile").statusCode());
        assertEquals(401, updatePlayerProfile(white, oldToken, "Renamed").statusCode());
        String newToken = token(white);
        assertNotEquals(oldToken, newToken);
        assertEquals(403, updatePlayerProfile(white, oldToken, "Renamed").statusCode());
        assertEquals("Alice", data(get(white, "/api/profile")).getAsJsonObject("profile").get("name").getAsString());
    }

    @Test void unavailablePlayerServicePreservesTheSessionProfileUntilRecovery() throws Exception {
        String token = token(white);
        assertEquals(200, updatePlayerProfile(white, token, "Alice").statusCode());
        var original = data(get(white, "/api/state"));
        int port = playerServer.uri().getPort();
        playerServer.close();

        var failure = updatePlayerProfile(white, token, "Renamed");

        assertEquals(503, failure.statusCode());
        assertEquals(token, data(failure).get("token").getAsString());
        assertEquals(original, data(get(white, "/api/state")));
        playerServer = createPlayerHttpServer(port);
        playerServer.start();
        assertEquals(200, updatePlayerProfile(white, token, "Recovered").statusCode());
        assertEquals("Recovered", data(get(white, "/api/profile")).getAsJsonObject("profile").get("name").getAsString());
    }

    @Test void reloadsTheProfileWhenTheNameWasSavedButTheAcknowledgementWasInvalid() throws Exception {
        String token = token(white);
        var original = data(get(white, "/api/state"));
        String playerId = original.getAsJsonObject("viewer").get("id").getAsString();
        int port = playerServer.uri().getPort();
        playerServer.close();
        playerServer = null;
        AtomicReference<String> savedProfile = new AtomicReference<>();
        AtomicReference<String> receivedCredential = new AtomicReference<>();
        Javalin remote = Javalin.create(config -> {
            config.routes.put("/players/name", context -> {
                var fields = JsonParser.parseString(new String(context.bodyInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                receivedCredential.set(fields.get("credential").getAsString());
                JsonObject profile = new JsonObject();
                profile.addProperty("id", playerId);
                profile.addProperty("name", fields.get("name").getAsString());
                savedProfile.set(profile.toString());
                context.contentType("application/json").result("{");
            });
            config.routes.post("/players/resolve", context -> context.contentType("application/json").result(savedProfile.get()));
        }).start("127.0.0.1", port);
        try {
            assertEquals(503, updatePlayerProfile(white, token, "Saved remotely").statusCode());
            assertEquals(original, data(get(white, "/api/state")));
            assertEquals(readBrowserSessionCredential(white), receivedCredential.get());

            var reloaded = get(white, "/api/profile");

            assertEquals(200, reloaded.statusCode());
            assertEquals("Saved remotely", data(reloaded).getAsJsonObject("profile").get("name").getAsString());
            assertEquals(data(reloaded).get("profile"), data(get(white, "/api/state")).get("viewer"));
        } finally {
            remote.stop();
        }
    }

    @Test void servesAnInitialBoardWithoutJoiningARoom() throws Exception {
        var response = get(white, "/api/state");
        assertEquals(200, response.statusCode());
        var preview = data(response);
        assertTrue(preview.get("room").isJsonNull());
        assertEquals(32, preview.getAsJsonObject("pieces").size());
        assertEquals("Guest", preview.getAsJsonObject("viewer").get("name").getAsString());
    }
    @Test void aPlayerServiceOutageRejectsNewSessionsButPreservesExistingPlayersAndGames() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        String code = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        Room saved = rooms.execute(code);
        int playerPort = playerServer.uri().getPort();
        playerServer.close();

        HttpClient newcomer = browser();
        var rejected = get(newcomer, "/api/state");
        assertEquals(503, rejected.statusCode());
        assertTrue(rejected.headers().firstValue("Set-Cookie").isEmpty());
        assertTrue(data(rejected).get("token").isJsonNull());
        assertSame(saved, rooms.execute(code));
        assertEquals(200, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e4")).statusCode());
        assertEquals(200, putGame(black, code, Map.of("token", blackToken, "from", "e7", "to", "e5")).statusCode());
        assertEquals(2, rooms.execute(code).game().moves().size());

        playerServer = createPlayerHttpServer(playerPort);
        playerServer.start();

        assertEquals(200, get(newcomer, "/api/state").statusCode());
        assertEquals(2, data(get(white, "/api/state")).getAsJsonObject("room").getAsJsonArray("moves").size());
    }

    @Test void profileRenamingSurvivesNewSessionsWithoutRewritingStoredParticipants(@TempDir Path directory) throws Exception {
        stop();
        AtomicLong elapsed = new AtomicLong();
        InstantSource time = () -> Instant.ofEpochMilli(elapsed.get());
        SqliteDatabase database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        start(new SqliteRoomRepository(database), time.withZone(ZoneOffset.UTC));
        String whiteToken = token(white);
        String code = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, token(black), code, "Bob").statusCode());
        assertEquals(200, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e4")).statusCode());
        var before = data(get(white, "/games/" + code));
        User original = rooms.execute(code).white();
        var cookies = assertInstanceOf(CookieManager.class, white.cookieHandler().orElseThrow()).getCookieStore().getCookies();
        String credential = cookies.stream().filter(cookie -> cookie.getName().equals("regalia"))
                .findFirst().orElseThrow().getValue();
        JsonObject request = new JsonObject();
        request.addProperty("credential", credential);
        request.addProperty("name", "Renamed");

        var response = white.send(HttpRequest.newBuilder(playerServer.uri().resolve("/players/name"))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(request.toString())).build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertEquals(new User(original.id(), "Renamed"), playerIdentity.resolve(credential));
        assertEquals(before, data(get(white, "/games/" + code)));
        elapsed.set(8 * 60 * 60 * 1000L + 1);
        var reopened = data(get(white, "/api/state"));
        assertEquals(original.id(), reopened.getAsJsonObject("viewer").get("id").getAsString());
        assertEquals("Renamed", reopened.getAsJsonObject("viewer").get("name").getAsString());
        assertTrue(reopened.get("room").isJsonNull());
        String newToken = reopened.get("token").getAsString();
        assertEquals(200, joinRoom(white, newToken, code, "Renamed").statusCode());
        Room stored = new SqliteRoomRepository(database).findByCode(code).orElseThrow();
        assertEquals(original, stored.white());
        assertEquals(1, stored.game().moves().size());
        assertEquals(before, data(get(white, "/games/" + code)));
    }

    @Test void twoBrowserSessionsCreateJoinMoveAndRefresh() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertTrue(created.getAsJsonObject("room").get("black").isJsonNull());
        assertTrue(created.getAsJsonObject("room").getAsJsonArray("moves").isEmpty());
        var joined = data(joinRoom(black, blackToken, code.toLowerCase(), "Bob")).getAsJsonObject("room");
        assertEquals("Alice", joined.getAsJsonObject("white").get("name").getAsString());
        assertEquals("Bob", joined.getAsJsonObject("black").get("name").getAsString());
        assertEquals(400, move(white, code, whiteToken, "e2", "e5").statusCode());
        assertEquals(400, move(white, code, whiteToken, "a1", "a4").statusCode());
        var unchanged = data(get(white, "/api/state"));
        assertEquals("White", unchanged.getAsJsonObject("room").get("turn").getAsString());
        assertTrue(unchanged.getAsJsonObject("room").getAsJsonArray("moves").isEmpty());
        assertEquals("WhitePawn", unchanged.getAsJsonObject("pieces").get("e2").getAsString());
        var moved = move(white, code, whiteToken, "e2", "e4");
        assertEquals(200, moved.statusCode());
        var first = data(moved);
        assertEquals("Black", first.getAsJsonObject("room").get("turn").getAsString());
        assertEquals("WhitePawn", first.getAsJsonObject("pieces").get("e4").getAsString());
        assertFalse(first.getAsJsonObject("pieces").has("e2"));
        var rejected = move(white, code, whiteToken, "d2", "d4");
        assertEquals(400, rejected.statusCode());
        assertEquals("It is not this user's turn", data(rejected).get("message").getAsString());
        var replied = data(move(black, code, blackToken, "e7", "e5"));
        assertEquals("White", replied.getAsJsonObject("room").get("turn").getAsString());
        var moves = data(get(white, "/api/state")).getAsJsonObject("room").getAsJsonArray("moves");
        assertEquals(2, moves.size());
        assertEquals("e5", moves.get(1).getAsJsonObject().get("to").getAsString());
        assertEquals(2, rooms.execute(code).game().moves().size());
    }

    @Test void rejectsInvalidTokensAndPreservesPlayerText() throws Exception {
        String csrf = token(white);
        var invalid = createGame(white, "wrong", "Alice");
        assertEquals(403, invalid.statusCode());
        assertEquals(csrf, token(white));
        assertEquals(403, createGame(white, "wrong", " ").statusCode());
        String name = "A <script>& {{TOKEN}}";
        var created = data(createGame(white, csrf, name));
        assertEquals(name, data(get(white, "/api/state")).getAsJsonObject("viewer").get("name").getAsString());
        assertEquals(name, created.getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
        String code = created.get("id").getAsString();
        var waiting = move(white, code, csrf, "e2", "e4");
        assertEquals(400, waiting.statusCode());
        assertEquals("Room must have two players before moving", data(waiting).get("message").getAsString());
        assertEquals(400, joinRoom(black, token(black), "MISSING", "Bob").statusCode());
        var left = data(stopViewingRoom(white, csrf));
        assertTrue(left.get("room").isJsonNull());
        assertNotNull(rooms.execute(created.getAsJsonObject("room").get("code").getAsString()));
    }

    @Test void retrievesAGameByIdWithoutJoiningOrChangingTheViewersRoom() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        var played = data(move(white, code, whiteToken, "e2", "e4"));
        Room original = rooms.execute(code);
        HttpClient viewer = browser();

        var response = get(viewer, "/games/" + code.toLowerCase(java.util.Locale.ROOT));
        assertEquals(200, response.statusCode());
        var game = data(response);
        assertEquals(code, game.get("id").getAsString());
        assertEquals(played.get("room"), game.get("room"));
        assertEquals(played.get("pieces"), game.get("pieces"));
        assertFalse(game.has("token"));
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        assertTrue(data(get(viewer, "/api/state")).get("room").isJsonNull());
        assertSame(original, rooms.execute(code));
    }

    @Test void movingUsesRoomMembershipRatherThanTheViewedRoomOrClaimedPlayerIdentity() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        String firstCode = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, blackToken, firstCode, "Bob").statusCode());
        Room firstRoom = rooms.execute(firstCode);
        String secondCode = data(createGame(white, whiteToken, "Alice in another room")).get("id").getAsString();
        try (HttpClient other = browser()) {
            assertEquals(200, joinRoom(other, token(other), secondCode, "Carol").statusCode());
            Room secondRoom = rooms.execute(secondCode);
            var blackBefore = data(get(black, "/api/state"));
            var whiteBefore = data(get(white, "/api/state"));

            var claimedIdentity = putGame(black, secondCode, Map.of("token", blackToken,
                    "userId", secondRoom.white().id(), "from", "e2", "to", "e4"));
            assertEquals(400, claimedIdentity.statusCode());
            assertEquals(403, putGame(black, secondCode, Map.of("token", whiteToken, "from", "e2", "to", "e4")).statusCode());
            assertSame(firstRoom, rooms.execute(firstCode));
            assertSame(secondRoom, rooms.execute(secondCode));
            assertEquals(blackBefore, data(get(black, "/api/state")));
            assertEquals(whiteBefore, data(get(white, "/api/state")));

            var played = putGame(white, firstCode, Map.of("token", whiteToken, "from", "e2", "to", "e4"));

            assertEquals(200, played.statusCode());
            assertEquals(1, data(played).getAsJsonObject("room").getAsJsonArray("moves").size());
            assertEquals("Alice", data(played).getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
            assertEquals(whiteBefore, data(get(white, "/api/state")));
            assertSame(secondRoom, rooms.execute(secondCode));
            assertEquals(firstRoom.white(), rooms.execute(firstCode).white());
            assertEquals(firstRoom.black(), rooms.execute(firstCode).black());
        }
    }

    @Test void createsAGameFromJsonAndReturnsItsRetrievableLocation() throws Exception {
        String whiteToken = token(white);
        var response = createGame(white, whiteToken, " Zoë ");
        assertEquals(201, response.statusCode());
        var created = data(response);
        String id = created.get("id").getAsString();
        assertEquals("/games/" + id, response.headers().firstValue("Location").orElseThrow());
        assertEquals("Zoë", created.getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
        assertEquals(32, created.getAsJsonObject("pieces").size());
        assertEquals(created, data(get(white, "/games/" + id)));
        var current = data(get(white, "/api/state"));
        assertEquals(created.get("room"), current.get("room"));
        assertEquals(created.get("pieces"), current.get("pieces"));
        assertEquals(200, joinRoom(black, token(black), id, "Bob").statusCode());
        assertEquals(200, move(white, id, whiteToken, "e2", "e4").statusCode());
    }

    @Test void invalidGameCreationPreservesTheExistingSessionAndGame() throws Exception {
        String token = token(white);
        var initial = createGame(white, token, "Alice");
        assertEquals(201, initial.statusCode());
        var original = data(get(white, "/api/state"));
        String code = original.getAsJsonObject("room").get("code").getAsString();
        Room saved = rooms.execute(code);

        assertEquals(403, createGame(white, "wrong", "Renamed").statusCode());
        assertEquals(400, createGame(white, token, " ").statusCode());
        for (String invalid : List.of("{", "[]", "null", "{} {}", "{\"name\":23}")) {
            assertEquals(400, postGame(white, invalid).statusCode(), invalid);
        }
        assertEquals(original, data(get(white, "/api/state")));
        assertSame(saved, rooms.execute(code));
    }

    @Test void keyedCreationReturnsTheSameLocationAndCurrentHistoryWithoutAcceptingAnotherActor() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var first = createGameOnce(white, whiteToken, "creation-1", " key001 ", "Alice");
        assertEquals(201, first.statusCode());
        assertEquals("/games/KEY001", first.headers().firstValue("Location").orElseThrow());
        assertEquals(data(get(white, "/api/state")).getAsJsonObject("viewer").get("id"),
                data(first).getAsJsonObject("room").getAsJsonObject("white").get("id"));
        assertEquals(200, joinRoom(black, blackToken, "KEY001", "Bob").statusCode());
        assertEquals(200, move(white, "KEY001", whiteToken, "e2", "e4").statusCode());
        var saved = rooms.execute("KEY001");

        var repeated = createGameOnce(white, whiteToken, "creation-1", "KEY001", " Alice ");

        assertEquals(201, repeated.statusCode());
        assertEquals(first.headers().firstValue("Location"), repeated.headers().firstValue("Location"));
        assertEquals(1, data(repeated).getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals(409, createGameOnce(black, blackToken, "creation-1", "KEY001", "Alice").statusCode());
        assertEquals(409, createGameOnce(white, whiteToken, "creation-1", "KEY002", "Alice").statusCode());
        assertEquals(409, createGameOnce(white, whiteToken, "creation-1", "KEY001", "Renamed").statusCode());
        assertEquals(saved, rooms.execute("KEY001"));
        assertEquals(404, get(white, "/games/KEY002").statusCode());
    }

    @Test void rejectedKeyedCreationPreservesTheSelectedRoomAndItsToken() throws Exception {
        String token = token(white);
        assertEquals(201, createGame(white, token, "Original").statusCode());
        var before = data(get(white, "/api/state"));
        String existingCode = before.getAsJsonObject("room").get("code").getAsString();
        for (String key : List.of("", " ", "x".repeat(129)))
            assertEquals(400, createGameOnce(white, token, key, "KEY002", "Rejected").statusCode());
        for (String code : new String[] {null, "", " ", "x".repeat(31), "A/B", "A B", "A?B"})
            assertEquals(400, createGameOnce(white, token, "creation-2", code, "Rejected").statusCode());
        assertEquals(403, createGameOnce(white, "wrong", "creation-2", "KEY002", "Rejected").statusCode());
        assertEquals(409, createGameOnce(white, token, "creation-2", existingCode, "Rejected").statusCode());
        for (String invalid : List.of("{\"operationKey\":12}", "{\"operationKey\":null}",
                "{\"operationKey\":\"creation-2\",\"code\":12}"))
            assertEquals(400, postGame(white, invalid).statusCode());
        assertEquals(before, data(get(white, "/api/state")));
        assertEquals(404, get(white, "/games/KEY002").statusCode());
        var withoutKey = new JsonObject();
        withoutKey.addProperty("token", token);
        withoutKey.addProperty("name", "Another");
        withoutKey.addProperty("code", 42);
        var generated = postGame(white, withoutKey.toString());
        assertEquals(201, generated.statusCode());
        assertTrue(data(generated).get("id").getAsString().matches("[A-F0-9]{6}"));
    }

    @Test void keyedCreationRecoversAfterStorageFailureAndServerRestart(@TempDir Path directory) throws Exception {
        stop();
        var database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        start(new SqliteRoomRepository(database));
        String token = token(white);
        assertEquals(201, createGameOnce(white, token, "persistent-key", "KEY001", "Alice").statusCode());
        String blackToken = token(black);
        assertEquals(200, joinRoom(black, blackToken, "KEY001", "Bob").statusCode());
        assertEquals(200, move(white, "KEY001", token, "e2", "e4").statusCode());
        var before = data(get(white, "/api/state"));
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_creation BEFORE INSERT ON room_creations
                    BEGIN SELECT RAISE(ABORT, 'Test creation failure'); END
                    """);
        }
        assertEquals(503, createGameOnce(white, token, "failed-key", "KEY002", "Rejected").statusCode());
        assertEquals(before, data(get(white, "/api/state")));
        assertEquals(404, get(white, "/games/KEY002").statusCode());
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DROP TRIGGER reject_creation");
        }
        stop();
        start(new SqliteRoomRepository(database));
        String restoredToken = token(white);
        var restored = createGameOnce(white, restoredToken, "persistent-key", "KEY001", "Alice");
        assertEquals(201, restored.statusCode());
        assertEquals(1, data(restored).getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals(201, createGameOnce(white, restoredToken, "failed-key", "KEY002", "Alice").statusCode());
    }

    @Test void gameCreationRequiresJsonAndLimitsTheRequestBody() throws Exception {
        var wrongType = white.send(HttpRequest.newBuilder(server.uri().resolve("/games"))
                .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(415, wrongType.statusCode());
        assertEquals(413, postGame(white, "x".repeat(8193)).statusCode());
    }

    @Test void rejectsMissingGamesUnsupportedMethodsAndInvalidGameRoutes() throws Exception {
        var missing = get(white, "/games/MISSING");
        assertEquals(404, missing.statusCode());
        assertEquals("Game not found.", data(missing).get("message").getAsString());
        assertEquals(405, get(white, "/games").statusCode());
        for (String path : List.of("/games/", "/games/ABC123/moves", "/gamesABC123")) {
            assertEquals(404, get(white, path).statusCode(), path);
        }
        var unsupported = white.send(HttpRequest.newBuilder(server.uri().resolve("/games/ABC123"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, unsupported.statusCode());
        assertEquals("GET, PUT", unsupported.headers().firstValue("Allow").orElseThrow());
    }

    @Test void recordsJsonMovesForBothBrowserSessions() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        String code = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());

        var response = putGame(white, code.toLowerCase(java.util.Locale.ROOT),
                Map.of("token", whiteToken, "from", "e2", "to", "e4"));
        assertEquals(200, response.statusCode());
        var first = data(response);
        assertEquals(code, first.get("id").getAsString());
        assertEquals("WhitePawn", first.getAsJsonObject("pieces").get("e4").getAsString());
        assertFalse(first.getAsJsonObject("pieces").has("e2"));
        assertEquals("Black", first.getAsJsonObject("room").get("turn").getAsString());
        assertEquals(first, data(get(black, "/games/" + code)));

        JsonObject reply = new JsonObject();
        reply.addProperty("token", blackToken);
        reply.addProperty("from", "e7");
        reply.addProperty("to", "e5");
        var direct = putGame(black, server.uri().resolve("/games/" + code), reply.toString());
        assertEquals(200, direct.statusCode());
        var played = data(direct);
        assertEquals("White", played.getAsJsonObject("room").get("turn").getAsString());
        assertEquals(2, played.getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals(played, data(get(white, "/games/" + code)));
        for (HttpClient player : List.of(white, black)) {
            var snapshot = data(get(player, "/api/state"));
            assertEquals(played.get("room"), snapshot.get("room"));
            assertEquals(played.get("pieces"), snapshot.get("pieces"));
        }
    }

    @Test void invalidJsonMovesPreserveTheGameAndBrowserSessions() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        String code = data(createGame(white, whiteToken, "Alice")).get("id").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        var original = data(get(white, "/api/state"));
        Room saved = rooms.execute(code);
        URI uri = server.uri().resolve("/games/" + code);

        assertEquals(403, putGame(white, code, Map.of("token", "wrong", "from", "invalid", "to", "e4")).statusCode());
        assertEquals(400, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e5")).statusCode());
        assertEquals(400, putGame(white, code, Map.of("token", whiteToken, "from", "a1", "to", "a4")).statusCode());
        assertEquals(400, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e4", "promotion", "king")).statusCode());
        assertEquals(400, putGame(white, code, Map.of("token", whiteToken, "from", "e2")).statusCode());
        assertEquals(400, putGame(black, code, Map.of("token", blackToken, "from", "e7", "to", "e5")).statusCode());
        for (String invalid : List.of("{", "[]", "null", "{} {}", "{\"from\":23}")) {
            var response = putGame(white, uri, invalid);
            assertEquals(400, response.statusCode(), invalid);
            assertTrue(data(response).has("message"));
        }
        HttpClient outsider = browser();
        assertEquals(400, putGame(outsider, code, Map.of("token", token(outsider), "from", "e2", "to", "e4")).statusCode());
        assertTrue(data(get(outsider, "/api/state")).get("room").isJsonNull());
        assertEquals(original, data(get(white, "/api/state")));
        assertSame(saved, rooms.execute(code));
    }

    @Test void jsonMovesRequireAnExistingGameJsonContentAndALimitedBody() throws Exception {
        String whiteToken = token(white);
        var missing = putGame(white, "MISSING", Map.of("token", whiteToken, "from", "e2", "to", "e4"));
        assertEquals(404, missing.statusCode());
        assertEquals("Game not found.", data(missing).get("message").getAsString());
        assertTrue(data(get(white, "/api/state")).get("room").isJsonNull());
        URI uri = server.uri().resolve("/games/MISSING");
        var wrongType = white.send(HttpRequest.newBuilder(uri).header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(415, wrongType.statusCode());
        assertEquals("Expected application/json.", data(wrongType).get("message").getAsString());
        var oversized = putGame(white, uri, "x".repeat(8193));
        assertEquals(413, oversized.statusCode());
        assertEquals("Request too large", data(oversized).get("message").getAsString());
        var directOversized = putGame(white, server.uri().resolve("/games/MISSING"), "x".repeat(8193));
        assertEquals(413, directOversized.statusCode());
        assertEquals("Request too large", data(directOversized).get("message").getAsString());
    }

    @Test void concurrentJoinRequestsCannotClaimTheSameSeat() throws Exception {
        String whiteToken = token(white);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        HttpClient challenger = browser();
        var clients = List.of(black, challenger);
        var tokens = List.of(token(black), token(challenger));
        var pending = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int index = 0; index < clients.size(); index++) {
            var request = roomEntryRequest(tokens.get(index), code, "Opponent");
            pending.add(clients.get(index).sendAsync(request, HttpResponse.BodyHandlers.ofString()));
        }
        var statuses = pending.stream().map(CompletableFuture::join).map(HttpResponse::statusCode).sorted().toList();

        assertEquals(List.of(200, 400), statuses);
        assertNotNull(rooms.execute(code).black());
    }

    @Test void bothPlayersCanReopenAndContinueAfterRestart(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("rooms.sqlite");
        SqliteDatabase database = new SqliteDatabase(path);
        database.initialize();
        stop();
        start(new SqliteRoomRepository(database));
        String whiteToken = token(white);
        String blackToken = token(black);
        var createdResponse = createGame(white, whiteToken, "Alice");
        assertEquals(201, createdResponse.statusCode());
        var created = data(createdResponse);
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, putGame(white, code, Map.of("token", whiteToken, "from", "e2", "to", "e4")).statusCode());
        var beforeRestart = data(move(black, code, blackToken, "e7", "e5"));
        stop();
        database = new SqliteDatabase(path);
        database.initialize();
        start(new SqliteRoomRepository(database));

        var savedGame = get(browser(), "/games/" + code);
        assertEquals(200, savedGame.statusCode());
        assertEquals(beforeRestart.get("room"), data(savedGame).get("room"));
        assertEquals(beforeRestart.get("pieces"), data(savedGame).get("pieces"));
        String newWhiteToken = token(white);
        String newBlackToken = token(black);
        assertNotEquals(whiteToken, newWhiteToken);
        assertNotEquals(blackToken, newBlackToken);
        HttpClient outsider = browser();
        assertEquals(400, joinRoom(outsider, token(outsider), code, "Alice").statusCode());
        var reopenedWhite = joinRoom(white, newWhiteToken, code, "Alice");
        var reopenedBlack = joinRoom(black, newBlackToken, code, "Bob");
        assertEquals(200, reopenedWhite.statusCode());
        assertEquals(200, reopenedBlack.statusCode());
        assertEquals(beforeRestart.get("room"), data(reopenedWhite).get("room"));
        assertEquals(beforeRestart.get("room"), data(reopenedBlack).get("room"));
        assertEquals(beforeRestart.get("pieces"), data(reopenedWhite).get("pieces"));
        assertEquals(200, move(white, code, newWhiteToken, "g1", "f3").statusCode());
        var continued = data(get(black, "/api/state")).getAsJsonObject("room");
        assertEquals(3, continued.getAsJsonArray("moves").size());
        assertEquals("Black", continued.get("turn").getAsString());
    }

    @Test void rejectsIgnoringCheckWithoutChangingTheGameAndAcceptsBlockingIt() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, move(white, code, whiteToken, "e2", "e4").statusCode());
        assertEquals(200, move(black, code, blackToken, "e7", "e5").statusCode());
        assertEquals(200, move(white, code, whiteToken, "f2", "f3").statusCode());
        var attack = move(black, code, blackToken, "d8", "h4");
        assertEquals(200, attack.statusCode());
        var attackedRoom = data(attack).getAsJsonObject("room");
        assertTrue(attackedRoom.get("inCheck").getAsBoolean());
        assertEquals("White", attackedRoom.get("turn").getAsString());
        assertEquals(attackedRoom, data(get(white, "/api/state")).getAsJsonObject("room"));
        Room inCheck = rooms.execute(code);

        var rejected = move(white, code, whiteToken, "a2", "a3");
        assertEquals(400, rejected.statusCode());
        assertEquals("Your king would be in check.", data(rejected).get("message").getAsString());
        assertSame(inCheck, rooms.execute(code));

        var blocked = move(white, code, whiteToken, "g2", "g3");
        assertEquals(200, blocked.statusCode());
        var updated = data(get(black, "/api/state"));
        assertEquals("Black", updated.getAsJsonObject("room").get("turn").getAsString());
        assertFalse(updated.getAsJsonObject("room").get("inCheck").getAsBoolean());
        assertEquals(5, updated.getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals("WhitePawn", updated.getAsJsonObject("pieces").get("g3").getAsString());
    }

    @Test void reportsAnAbsentOpponentAndTheirReturnWithoutChangingTheGame() throws Exception {
        AtomicLong elapsed = new AtomicLong();
        InstantSource time = () -> Instant.ofEpochMilli(elapsed.get());
        stop();
        start(new InMemoryRoomRepository(), time.withZone(ZoneOffset.UTC));
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        var joined = joinRoom(black, blackToken, code, "Bob");
        assertEquals(200, joined.statusCode());
        assertPresence(data(joined), true, true);
        var played = data(move(white, code, whiteToken, "e2", "e4"));

        elapsed.set(15_000);
        var inactive = data(get(white, "/api/state"));
        assertPresence(inactive, true, false);
        assertEquals(played.get("room"), inactive.get("room"));
        assertEquals(played.get("pieces"), inactive.get("pieces"));

        assertPresence(data(get(black, "/api/state")), true, true);
        assertPresence(data(get(white, "/api/state")), true, true);
        var unsupported = get(black, "/api/rooms/view");
        assertEquals(405, unsupported.statusCode());
        assertEquals("DELETE", unsupported.headers().firstValue("Allow").orElseThrow());
        assertEquals(403, stopViewingRoom(black, whiteToken).statusCode());
        assertEquals(played.get("room"), data(get(black, "/api/state")).get("room"));
        for (int attempt = 0; attempt < 2; attempt++) {
            var cleared = stopViewingRoom(black, blackToken);
            assertEquals(200, cleared.statusCode());
            assertTrue(data(cleared).get("room").isJsonNull());
        }
        assertPresence(data(get(white, "/api/state")), true, false);
        var returned = joinRoom(black, blackToken, code, "Bob");
        assertEquals(200, returned.statusCode());
        assertPresence(data(returned), true, true);
        assertEquals(played.get("room"), data(returned).get("room"));
    }

    private void assertPresence(JsonObject snapshot, boolean whiteConnected, boolean blackConnected) {
        var presence = snapshot.getAsJsonObject("presence");
        assertEquals(whiteConnected, presence.get("whiteConnected").getAsBoolean());
        assertEquals(blackConnected, presence.get("blackConnected").getAsBoolean());
    }

    @Test void jsonSnapshotsPreserveUnicodeEscapingAndStructuredHistory() {
        User user = new User("a&b", "Zoë \"<&>\" +\n♟");
        Room waiting = Room.create("C&1", user);
        Room room = waiting.join(new User("b", "Renée"));
        room = room.move(user, new Move(Square.at("e2"), Square.at("e4")));
        RoomJsonCodec codec = new RoomJsonCodec();
        var snapshot = JsonParser.parseString(codec.snapshot(room, user, "token", "Ready", true, false)).getAsJsonObject();
        assertEquals(user.name(), snapshot.getAsJsonObject("viewer").get("name").getAsString());
        assertEquals("C&1", snapshot.getAsJsonObject("room").get("code").getAsString());
        assertEquals("e2", snapshot.getAsJsonObject("room").getAsJsonArray("moves").get(0).getAsJsonObject().get("from").getAsString());
        assertEquals("WhitePawn", snapshot.getAsJsonObject("pieces").get("e4").getAsString());
        assertEquals(0, waiting.game().moves().size());
    }

    @Test void bothPlayersReceiveTheWinnerAfterCheckmate() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, move(white, code, whiteToken, "f2", "f3").statusCode());
        assertEquals(200, move(black, code, blackToken, "e7", "e5").statusCode());
        var beforeCheckmate = move(white, code, whiteToken, "g2", "g4");
        assertEquals(200, beforeCheckmate.statusCode());
        assertTrue(data(beforeCheckmate).getAsJsonObject("room").get("winner").isJsonNull());

        var checkmate = move(black, code, blackToken, "d8", "h4");
        assertEquals(200, checkmate.statusCode());
        var finalRoom = data(checkmate).getAsJsonObject("room");
        assertEquals("Black", finalRoom.get("winner").getAsString());
        assertFalse(finalRoom.get("stalemate").getAsBoolean());
        assertEquals(4, finalRoom.getAsJsonArray("moves").size());
        assertEquals(400, move(white, code, whiteToken, "a2", "a3").statusCode());
        assertEquals(finalRoom, data(get(white, "/api/state")).getAsJsonObject("room"));
    }

    @Test void bothPlayersReceiveStalemateWithoutAWinner() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        var moves = List.of("e2e3", "a7a5", "d1h5", "a8a6", "h5a5", "h7h5", "a5c7", "a6h6", "h2h4", "f7f6",
                "c7d7", "e8f7", "d7b7", "d8d3", "b7b8", "d3h7", "b8c8", "f7g6", "c8e6");
        for (int index = 0; index < moves.size(); index++) {
            String squares = moves.get(index);
            boolean whiteTurn = index % 2 == 0;
            var response = move(whiteTurn ? white : black, code, whiteTurn ? whiteToken : blackToken,
                    squares.substring(0, 2), squares.substring(2));
            assertEquals(200, response.statusCode(), squares);
            var room = data(response).getAsJsonObject("room");
            assertEquals(index == moves.size() - 1, room.get("stalemate").getAsBoolean(), squares);
            assertTrue(room.get("winner").isJsonNull(), squares);
        }

        var finalRoom = data(get(white, "/api/state")).getAsJsonObject("room");
        assertEquals(moves.size(), finalRoom.getAsJsonArray("moves").size());
        assertEquals(400, move(black, code, blackToken, "g6", "f5").statusCode());
        assertEquals(finalRoom, data(get(black, "/api/state")).getAsJsonObject("room"));
    }

    @Test void acceptsAPromotionChoiceAndReturnsItInBothPlayersHistory() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        var moves = List.of("a2a4", "h7h5", "a4a5", "h5h4", "a5a6", "h4h3", "a6b7", "h3g2");
        for (int index = 0; index < moves.size(); index++) {
            String squares = moves.get(index);
            boolean whiteTurn = index % 2 == 0;
            assertEquals(200, move(whiteTurn ? white : black, code, whiteTurn ? whiteToken : blackToken,
                    squares.substring(0, 2), squares.substring(2)).statusCode(), squares);
        }
        Room beforePromotion = rooms.execute(code);
        var invalid = putGame(white, code, Map.of("token", whiteToken, "from", "b7", "to", "a8", "promotion", "king"));
        assertEquals(400, invalid.statusCode());
        assertSame(beforePromotion, rooms.execute(code));

        var response = putGame(white, code, Map.of("token", whiteToken, "from", "b7", "to", "a8", "promotion", " Knight "));
        assertEquals(200, response.statusCode());
        var promoted = data(response);
        var opponent = data(get(black, "/api/state"));
        assertEquals("WhiteKnight", promoted.getAsJsonObject("pieces").get("a8").getAsString());
        assertEquals(promoted.getAsJsonObject("pieces"), opponent.getAsJsonObject("pieces"));
        var history = promoted.getAsJsonObject("room").getAsJsonArray("moves");
        assertEquals("knight", history.get(history.size() - 1).getAsJsonObject().get("promotion").getAsString());
        assertEquals(history, opponent.getAsJsonObject("room").getAsJsonArray("moves"));
    }

    @Test void bothPlayersSeeAnEnPassantCaptureThroughAnOrdinaryMoveRequest() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, move(white, code, whiteToken, "e2", "e4").statusCode());
        assertEquals(200, move(black, code, blackToken, "a7", "a6").statusCode());
        assertEquals(200, move(white, code, whiteToken, "e4", "e5").statusCode());
        assertEquals(200, move(black, code, blackToken, "d7", "d5").statusCode());

        var response = move(white, code, whiteToken, "e5", "d6");
        assertEquals(200, response.statusCode());
        var captured = data(response);
        var board = captured.getAsJsonObject("pieces");
        assertEquals("WhitePawn", board.get("d6").getAsString());
        assertFalse(board.has("d5"));
        assertFalse(board.has("e5"));

        var opponent = data(get(black, "/api/state"));
        assertEquals(board, opponent.getAsJsonObject("pieces"));
        assertEquals(captured.getAsJsonObject("room"), opponent.getAsJsonObject("room"));
        assertEquals(5, opponent.getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals("Black", opponent.getAsJsonObject("room").get("turn").getAsString());
    }

    @Test void castlingUpdatesBothPlayersAndPlayContinuesFromTheNewSquares() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertEquals(200, move(white, code, whiteToken, "e2", "e4").statusCode());
        assertEquals(200, move(black, code, blackToken, "e7", "e5").statusCode());
        assertEquals(200, move(white, code, whiteToken, "g1", "f3").statusCode());
        assertEquals(200, move(black, code, blackToken, "g8", "f6").statusCode());
        assertEquals(200, move(white, code, whiteToken, "f1", "e2").statusCode());
        assertEquals(200, move(black, code, blackToken, "f8", "e7").statusCode());

        var response = move(white, code, whiteToken, "e1", "g1");
        assertEquals(200, response.statusCode());
        var castled = data(response);
        var board = castled.getAsJsonObject("pieces");
        assertEquals("WhiteKing", board.get("g1").getAsString());
        assertEquals("WhiteRook", board.get("f1").getAsString());
        assertFalse(board.has("e1"));
        assertFalse(board.has("h1"));

        var opponent = data(get(black, "/api/state"));
        assertEquals(board, opponent.getAsJsonObject("pieces"));
        assertEquals(castled.getAsJsonObject("room"), opponent.getAsJsonObject("room"));
        assertEquals(7, opponent.getAsJsonObject("room").getAsJsonArray("moves").size());
        assertEquals("Black", opponent.getAsJsonObject("room").get("turn").getAsString());

        assertEquals(200, move(black, code, blackToken, "e8", "g8").statusCode());
        assertEquals(200, move(white, code, whiteToken, "g1", "h1").statusCode());
        assertEquals(200, move(black, code, blackToken, "d7", "d6").statusCode());
        var rookMoved = move(white, code, whiteToken, "f1", "e1");
        assertEquals(200, rookMoved.statusCode());
        var latest = data(rookMoved);
        assertEquals("WhiteKing", latest.getAsJsonObject("pieces").get("h1").getAsString());
        assertEquals("WhiteRook", latest.getAsJsonObject("pieces").get("e1").getAsString());
        assertEquals(11, latest.getAsJsonObject("room").getAsJsonArray("moves").size());
    }

    @Test void rejectedRoomRequestsPreserveSessionAndRoom() throws Exception {
        String csrf = token(white);
        var created = data(createGame(white, csrf, "Alice"));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        Room original = rooms.execute(code);
        assertEquals(400, joinRoom(white, csrf, "MISSING", "Renamed").statusCode());
        assertEquals(400, createGame(white, csrf, "a".repeat(41)).statusCode());
        var current = data(get(white, "/api/state"));
        assertEquals("Alice", current.getAsJsonObject("viewer").get("name").getAsString());
        assertEquals(code, current.getAsJsonObject("room").get("code").getAsString());
        assertSame(original, rooms.execute(code));
    }

    @Test void usesCookieIdentityAndPreservesMovesAfterRejectedRequests() throws Exception {
        String whiteToken = token(white);
        String blackToken = token(black);
        var created = data(createGame(white, whiteToken, " Alice "));
        String code = created.getAsJsonObject("room").get("code").getAsString();
        assertEquals("Alice", created.getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
        assertEquals(200, joinRoom(black, blackToken, " " + code.toLowerCase() + " ", "Bob").statusCode());
        Room original = rooms.execute(code);
        assertEquals(400, putGame(black, code, Map.of("token", blackToken, "userId",
                created.getAsJsonObject("room").getAsJsonObject("white").get("id").getAsString(), "from", "e2", "to", "e4")).statusCode());
        assertEquals(400, move(white, code, whiteToken, "a1", "a2").statusCode());
        assertEquals(400, move(white, code, whiteToken, "z9", "a2").statusCode());
        assertSame(original, rooms.execute(code));
        assertEquals(200, joinRoom(black, blackToken, code, "Bob").statusCode());
        assertSame(original, rooms.execute(code));
        HttpClient outsider = browser();
        String outsiderToken = token(outsider);
        assertEquals(400, joinRoom(outsider, outsiderToken, code, "Other").statusCode());
        assertTrue(data(get(outsider, "/api/state")).get("room").isJsonNull());
    }

    @Test void rejectsUnknownRoutesMethodsAndOversizedRequests() throws Exception {
        var missing = get(white, "/api/unknown");
        assertEquals(404, missing.statusCode());
        assertEquals("Not found", data(missing).get("message").getAsString());
        assertTrue(data(missing).get("token").isJsonNull());
        assertEquals(404, get(white, "/rooms").statusCode());
        var wrongMethod = white.send(HttpRequest.newBuilder(server.uri().resolve("/api/state"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, wrongMethod.statusCode());
        assertEquals("Method not allowed", data(wrongMethod).get("message").getAsString());
        var oversized = white.send(HttpRequest.newBuilder(server.uri().resolve("/api/rooms/view"))
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString(" ".repeat(8193))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(413, oversized.statusCode());
        assertEquals("Request too large", data(oversized).get("message").getAsString());
        assertTrue(data(get(white, "/api/state")).get("room").isJsonNull());
    }
}
