package software.ulpgc.chess.gameservice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationStore;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.InMemoryRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteGameCreationStore;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.*;
import software.ulpgc.chess.gameservice.infrastructure.http.CoordinatorRequests;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class InternalRoomCreationHttpTest {
    private static final String TOKEN = "test-coordinator-token-0123456789abcdef";
    private static final String REQUEST = "{\"operationKey\":\"operation-1\",\"code\":\"ROOM01\",\"playerId\":\"white\",\"name\":\"Recorded Alice\"}";
    private static final String GAME_ID = "81a81d28-ad51-4e98-b2be-44246e347501";
    private static final String GAME_REQUEST = """
            {"operationKey":"game-operation","whiteId":"white"}
            """;
    private static final Instant CREATED_AT = Instant.parse("2025-03-04T05:06:07Z");
    @TempDir Path directory;
    private final InMemoryRoomRepository repository = new InMemoryRoomRepository();
    private SqliteDatabase database;
    private HttpClient client;
    private GameHttpServer server;

    @BeforeEach void start() {
        database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        start(repository, true);
    }

    private void start(RoomCreationStore creations, boolean enabled) {
        if (server != null) server.close();
        var accounts = new GuestAccountServices();
        var access = new AccountAccessUseCases(accounts, accounts);
        var sessions = new BrowserSessions(credential -> new User("visitor", "Guest"), access);
        var codec = new RoomJsonCodec();
        var create = new CreateRoomUseCase(repository);
        var createOnce = new CreateRoomOnceUseCase(creations);
        var get = new GetRoomUseCase(repository);
        var move = new MoveUseCase(repository);
        var rooms = new RoomApiHandler(get, new EnterRoomUseCase(get, new JoinRoomUseCase(repository, repository)), sessions, codec);
        var games = new GameApiHandler(create, createOnce, get, move, sessions, codec);
        var profiles = new PlayerProfileApiHandler(new PlayerProfileUseCases(credential -> new User("visitor", "Guest"),
                (credential, name) -> new User("visitor", name)), sessions, codec);
        var browserAccounts = new BrowserAccountApiHandler(access, sessions);
        var coordinator = new CoordinatorRequests(TOKEN, codec);
        var roomCommands = new InternalRoomCommandsHandler(coordinator, createOnce, codec, null, code -> CREATED_AT);
        var storedGames = new SqliteRoomRepository(database);
        server = enabled ? new GameHttpServer(0, rooms, games, profiles, browserAccounts,
                roomCommands,
                new InternalGameCommandsHandler(coordinator, codec, storedGames,
                        new SqliteGameCreationStore(database), storedGames, roomCommands), null)
                : new GameHttpServer(0, rooms, games, profiles, browserAccounts);
        server.start();
    }

    @AfterEach void stop() {
        if (server != null) server.close();
        if (client != null) client.close();
    }

    @Test void unconfiguredServersHaveNoInternalCreationRoute() throws Exception {
        start(repository, false);
        assertEquals(404, post(REQUEST, "Bearer " + TOKEN, "application/json").statusCode());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer browser-account-token", "Basic test-coordinator-token-0123456789abcdef"})
    void browserSessionsAndJsonSecretsCannotAuthenticateTheCoordinator(String authorization) throws Exception {
        JsonObject before = state();
        String body = REQUEST.replace("}", ",\"token\":\"" + TOKEN + "\"}");
        var response = post(body, authorization.isEmpty() ? null : authorization, "application/json");
        assertEquals(401, response.statusCode());
        assertEquals("Bearer realm=\"match-coordinator\"", response.headers().firstValue("WWW-Authenticate").orElseThrow());
        assertFalse(response.body().contains(TOKEN));
        assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
        assertEquals(before, state());
    }

    @Test void authenticatedRetriesReturnThePlayedRoomWithoutChangingBrowserState() throws Exception {
        JsonObject before = state();
        var first = post(REQUEST, "Bearer " + TOKEN, "application/json; charset=UTF-8");
        assertEquals(201, first.statusCode());
        assertEquals("/games/ROOM01", first.headers().firstValue("Location").orElseThrow());
        assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
        assertTrue(first.headers().allValues("Set-Cookie").isEmpty());
        Room initial = repository.findByCode("ROOM01").orElseThrow();
        Room played = initial.join(new User("black", "Recorded Bob"))
                .move(initial.white(), new Move(Square.at("e2"), Square.at("e4")));
        repository.save(played);

        var retry = post(REQUEST, "Bearer " + TOKEN, "application/json");
        assertEquals(201, retry.statusCode());
        var saved = JsonParser.parseString(retry.body()).getAsJsonObject();
        assertEquals(CREATED_AT.toString(), saved.remove("createdAt").getAsString());
        assertEquals(JsonParser.parseString(new RoomJsonCodec().game(played)), saved);
        assertEquals(played, repository.findByCode("ROOM01").orElseThrow());
        assertEquals(before, state());
        assertFalse(retry.body().contains(TOKEN));
    }

    @Test void acceptsASeparateGameIdAndRejectsReplacingOrReusingIt() throws Exception {
        JsonObject body = JsonParser.parseString(REQUEST).getAsJsonObject();
        body.addProperty("gameId", "ROOM01");
        assertEquals(400, post(body.toString(), "Bearer " + TOKEN, "application/json").statusCode());
        assertTrue(repository.findByCode("ROOM01").isEmpty());

        String gameId = "6cd7166e-7627-4e98-9ba9-cc180acfddcd";
        body.addProperty("gameId", gameId);
        var first = post(body.toString(), "Bearer " + TOKEN, "application/json");
        assertEquals(201, first.statusCode());
        assertEquals("/games/ROOM01", first.headers().firstValue("Location").orElseThrow());
        assertEquals(gameId, JsonParser.parseString(first.body()).getAsJsonObject().get("id").getAsString());
        assertEquals(first.body(), post(body.toString(), "Bearer " + TOKEN, "application/json").body());

        body.addProperty("gameId", "edcd716e-7627-4e98-9ba9-cc180acfddcd");
        assertEquals(409, post(body.toString(), "Bearer " + TOKEN, "application/json").statusCode());
        body.addProperty("gameId", gameId);
        body.addProperty("code", "ROOM02");
        body.addProperty("operationKey", "operation-2");
        assertEquals(409, post(body.toString(), "Bearer " + TOKEN, "application/json").statusCode());
        assertEquals(gameId, repository.findByCode("ROOM01").orElseThrow().game().id());
        assertTrue(repository.findByCode("ROOM02").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"code", "playerId", "name", "operationKey"})
    void conflictingRequestsCannotReplaceTheRoomOrItsCreator(String field) throws Exception {
        assertEquals(201, post(REQUEST, "Bearer " + TOKEN, "application/json").statusCode());
        Room original = repository.findByCode("ROOM01").orElseThrow();
        JsonObject conflict = JsonParser.parseString(REQUEST).getAsJsonObject();
        conflict.addProperty(field, "OTHER");
        assertEquals(409, post(conflict.toString(), "Bearer " + TOKEN, "application/json").statusCode());
        assertEquals(original, repository.findByCode("ROOM01").orElseThrow());
        assertTrue(repository.findByCode("OTHER").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "[]", "{", "{\"operationKey\":42}",
            "{\"operationKey\":null}", "{\"operationKey\":\"\",\"code\":\"ROOM01\",\"playerId\":\"white\",\"name\":\"Alice\"}"})
    void incompleteOrMalformedRequestsLeaveStorageUnchanged(String body) throws Exception {
        assertEquals(400, post(body, "Bearer " + TOKEN, "application/json").statusCode());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"code", "playerId", "name", "operationKey"})
    void everyCreationFieldIsRequired(String field) throws Exception {
        JsonObject body = JsonParser.parseString(REQUEST).getAsJsonObject();
        body.remove(field);
        assertEquals(400, post(body.toString(), "Bearer " + TOKEN, "application/json").statusCode());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @Test void internalCodesMustAlreadyBeCanonical() throws Exception {
        assertEquals(400, post(REQUEST.replace("ROOM01", " room01 "), "Bearer " + TOKEN, "application/json").statusCode());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @Test void transportLimitsAndMethodRestrictionsAreExplicit() throws Exception {
        assertEquals(415, post(REQUEST, "Bearer " + TOKEN, "text/plain").statusCode());
        assertEquals(413, post(" ".repeat(8193), "Bearer " + TOKEN, "application/json").statusCode());
        var response = client.send(HttpRequest.newBuilder(server.uri().resolve("/internal/rooms")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(405, response.statusCode());
        assertEquals("POST", response.headers().firstValue("Allow").orElseThrow());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @Test void unavailableStorageIsAnErrorRatherThanAnAcknowledgedCreation() throws Exception {
        start(creation -> { throw new IllegalStateException("Private storage failure."); }, true);
        var response = post(REQUEST, "Bearer " + TOKEN, "application/json");
        assertEquals(503, response.statusCode());
        assertFalse(response.body().contains("Private storage"));
        assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
        assertTrue(repository.findByCode("ROOM01").isEmpty());
    }

    @Test void invalidCoordinatorConfigurationCannotEnableTheHandler() {
        for (String token : new String[]{null, "", "short", "x".repeat(129), " ".repeat(32)})
            assertThrows(IllegalArgumentException.class, () -> new CoordinatorRequests(token, new RoomJsonCodec()));
    }

    @Test void createsAndRetriesAGameWithoutRoomMetadata() throws Exception {
        String path = "/internal/games/" + GAME_ID;
        assertEquals(401, putGame(GAME_ID, GAME_REQUEST, null).statusCode());
        assertEquals(400, putGame(GAME_ID, "{\"whiteId\":\"white\"}", TOKEN).statusCode());
        assertEquals(400, putGame(GAME_ID, """
                {"operationKey":"game-operation","whiteId":"white","roomCode":null}
                """, TOKEN).statusCode());
        assertEquals(400, putGame("ROOM01", GAME_REQUEST, TOKEN).statusCode());
        var saved = new SqliteRoomRepository(database);
        assertTrue(saved.findByGameId(GAME_ID).isEmpty());

        var created = putGame(GAME_ID, GAME_REQUEST, TOKEN);
        assertEquals(201, created.statusCode());
        assertEquals(path, created.headers().firstValue("Location").orElseThrow());
        assertTrue(created.headers().allValues("Set-Cookie").isEmpty());
        var expected = new GameWithSeats(Game.initial(GAME_ID), "white", null);
        var json = new RoomJsonCodec().internalGame(expected);
        assertEquals(JsonParser.parseString(json), JsonParser.parseString(created.body()));
        assertThrows(RoomCreationConflictException.class, () -> new CreateRoomOnceUseCase(saved)
                .execute("room-operation", "ROOM01", new User("white", "Recorded Alice"), GAME_ID));
        try (var connection = database.openConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT code FROM rooms")) {
            assertFalse(rows.next());
        }

        start(repository, true);
        var read = client.send(HttpRequest.newBuilder(server.uri().resolve(path))
                .header("Authorization", "Bearer " + TOKEN).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode());
        assertEquals(created.body(), read.body());
        var retry = putGame(GAME_ID, GAME_REQUEST, TOKEN);
        assertEquals(201, retry.statusCode());
        assertEquals(created.body(), retry.body());
        assertEquals(409, putGame(GAME_ID, GAME_REQUEST.replace("game-operation", "another-key"), TOKEN).statusCode());
        assertEquals(409, putGame(GAME_ID, GAME_REQUEST.replace("\"white\"", "\"visitor\""), TOKEN).statusCode());
        assertEquals(409, putGame("edcd716e-7627-4e98-9ba9-cc180acfddcd", GAME_REQUEST, TOKEN).statusCode());
        assertEquals(expected, saved.findByGameId(GAME_ID).orElseThrow());

        String assignment = """
                {"whiteId":"white","blackId":"black"}
                """;
        assertEquals(401, putGame(GAME_ID + "/black", assignment, null).statusCode());
        assertEquals(409, putGame(GAME_ID + "/black", assignment.replace("\"white\"", "\"wrong\""), TOKEN).statusCode());
        assertEquals(expected, saved.findByGameId(GAME_ID).orElseThrow());
        var assigned = putGame(GAME_ID + "/black", assignment, TOKEN);
        assertEquals(200, assigned.statusCode());
        assertEquals(assigned.body(), putGame(GAME_ID + "/black", assignment, TOKEN).body());
        assertEquals(409, putGame(GAME_ID + "/black", assignment.replace("\"black\"", "\"another\""), TOKEN).statusCode());
        assertEquals("black", saved.findByGameId(GAME_ID).orElseThrow().blackId());
        assertTrue(saved.findByCode("ROOM01").isEmpty());
    }

    @Test void failedSeatInsertRollsBackGameCreationAndAllowsRetry() throws Exception {
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_game_seat BEFORE INSERT ON game_seats
                    BEGIN SELECT RAISE(ABORT, 'Test seat write failure'); END
                    """);
        }
        assertEquals(503, putGame(GAME_ID, GAME_REQUEST, TOKEN).statusCode());
        assertTrue(new SqliteRoomRepository(database).findByGameId(GAME_ID).isEmpty());
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DROP TRIGGER reject_game_seat");
        }
        assertEquals(201, putGame(GAME_ID, GAME_REQUEST, TOKEN).statusCode());
        assertEquals(201, putGame(GAME_ID, GAME_REQUEST, TOKEN).statusCode());
    }

    private HttpResponse<String> putGame(String gameId, String body, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.uri().resolve("/internal/games/" + gameId))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject state() throws Exception {
        var response = client.send(HttpRequest.newBuilder(server.uri().resolve("/api/state")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private HttpResponse<String> post(String body, String authorization, String contentType) throws Exception {
        var request = HttpRequest.newBuilder(server.uri().resolve("/internal/rooms"))
                .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) request.header("Authorization", authorization);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
