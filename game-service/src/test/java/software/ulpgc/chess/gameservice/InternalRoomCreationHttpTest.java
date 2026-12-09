package software.ulpgc.chess.gameservice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationStore;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.adapters.*;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.*;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InternalRoomCreationHttpTest {
    private static final String TOKEN = "test-coordinator-token-0123456789abcdef";
    private static final String REQUEST = "{\"operationKey\":\"operation-1\",\"code\":\"ROOM01\",\"playerId\":\"white\",\"name\":\"Recorded Alice\"}";
    private static final Instant CREATED_AT = Instant.parse("2025-03-04T05:06:07Z");
    private final InMemoryRoomRepository repository = new InMemoryRoomRepository();
    private HttpClient client;
    private GameHttpServer server;

    @BeforeEach void start() {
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
        var move = new MoveUseCase(repository, repository);
        var rooms = new RoomApiHandler(get, new EnterRoomUseCase(get, new JoinRoomUseCase(repository, repository)), sessions, codec);
        var games = new GameApiHandler(create, createOnce, get, move, sessions, codec);
        var profiles = new PlayerProfileApiHandler(new PlayerProfileUseCases(credential -> new User("visitor", "Guest"),
                (credential, name) -> new User("visitor", name)), sessions, codec);
        var browserAccounts = new BrowserAccountApiHandler(access, sessions);
        server = enabled ? new GameHttpServer(0, rooms, games, profiles, browserAccounts,
                new InternalRoomCommandsHandler(TOKEN, createOnce, codec, null, code -> CREATED_AT, id -> Optional.empty()))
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
        var create = new CreateRoomOnceUseCase(repository);
        for (String token : new String[]{null, "", "short", "x".repeat(129), " ".repeat(32)})
            assertThrows(IllegalArgumentException.class, () -> new InternalRoomCommandsHandler(
                    token, create, new RoomJsonCodec(), null, code -> CREATED_AT, id -> Optional.empty()));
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
