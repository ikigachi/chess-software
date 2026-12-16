package software.ulpgc.chess.matchesservice;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.gameservice.application.ports.AccountAuthentication;
import software.ulpgc.chess.gameservice.application.ports.AccountRegistration;
import software.ulpgc.chess.gameservice.application.usecases.*;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteGameCreationStore;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteRoomRepository;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.*;
import software.ulpgc.chess.gameservice.infrastructure.http.CoordinatorRequests;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.matchesservice.application.ports.GameCreator;
import software.ulpgc.chess.matchesservice.application.usecases.CreateMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.EnterMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.GetMatchUseCase;
import software.ulpgc.chess.matchesservice.application.usecases.ListPlayerMatchesUseCase;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.HttpGameCommands;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.HttpGameReader;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.InternalMatchCommandsHandler;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.InternalMatchQueriesHandler;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.MatchesHttpServer;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCatalog;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.SqliteMatchCreationStore;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class MatchesHttpIntegrationTest {
    private static final String COORDINATOR_TOKEN = "test-matches-creation-key-0123456789";
    private static final String GATEWAY_TOKEN = "test-game-gateway-key-0123456789abc";
    private static final String GAME_ID = "c35919e3-7efa-4bb5-b175-248708034bdc";
    private static final String CREATION_REQUEST = """
            {"operationKey":"gateway-creation-1","code":"NEW003","playerId":"verified-player","name":"Recorded Guest"}
            """;
    private static final User MATCH_CREATOR = new User("verified-player", "Recorded Guest");
    @TempDir Path directory;
    private final HttpClient client = HttpClient.newHttpClient();
    private SqliteDatabase database;
    private SqliteRoomRepository repository;
    private Room original;
    private GameHttpServer source;
    private HttpGameReader games;
    private MatchesHttpServer matches;

    @BeforeEach void start() {
        database = new SqliteDatabase(directory.resolve("rooms.sqlite"));
        database.initialize();
        repository = new SqliteRoomRepository(database);
        var white = new User("alice", "Recorded Alice");
        var black = new User("bob", "Recorded Bob");
        original = new Room("ABC123", white, black, Game.initial(GAME_ID))
                .move(white, new Move(Square.at("e2"), Square.at("e4")))
                .move(black, new Move(Square.at("e7"), Square.at("e5")));
        repository.save(original);
        openCreationStore();
        startServices();
    }

    private void startServices() {
        var unusedAccounts = new UnusedAccountServices();
        var access = new AccountAccessUseCases(unusedAccounts, unusedAccounts);
        var sessions = new BrowserSessions(credential -> { throw new AssertionError("A service call resolved a guest."); }, access);
        var codec = new RoomJsonCodec();
        var get = new GetRoomUseCase(repository);
        var create = new CreateRoomUseCase(repository);
        var createOnce = new CreateRoomOnceUseCase(repository);
        var move = new MoveUseCase(repository);
        var enter = new EnterRoomUseCase(get, new JoinRoomUseCase(repository, repository));
        var rooms = new RoomApiHandler(get, enter, sessions, codec);
        var handler = new GameApiHandler(create, createOnce, get, move, sessions, codec);
        var profiles = new PlayerProfileApiHandler(new PlayerProfileUseCases(
                credential -> { throw new AssertionError(); }, (credential, name) -> { throw new AssertionError(); }), sessions, codec);
        var coordinator = new CoordinatorRequests(COORDINATOR_TOKEN, codec);
        var roomCommands = new InternalRoomCommandsHandler(coordinator, createOnce, codec, enter, repository);
        source = new GameHttpServer(0, rooms, handler, profiles, new BrowserAccountApiHandler(access, sessions),
                roomCommands, new InternalGameCommandsHandler(coordinator, codec, repository,
                        new SqliteGameCreationStore(database), repository, roomCommands), null);
        source.start();
        games = new HttpGameReader(source.uri(), COORDINATOR_TOKEN);
        matches = new MatchesHttpServer(0, matchQueries());
        matches.start();
    }

    @AfterEach void stop() {
        if (matches != null) matches.close();
        if (games != null) games.close();
        if (source != null) source.close();
        client.close();
    }

    private HttpResponse<String> query(String code) throws Exception {
        return client.send(HttpRequest.newBuilder(matches.uri().resolve("/matches/" + code))
                .header("Cookie", "regalia=untrusted-cookie").GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void queriesRecordedParticipantsAndCurrentGameWithoutCreatingSessionsOrWritingStorage() throws Exception {
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE rooms SET created_at = '2025-03-04 05:06:07' WHERE code = 'ABC123'");
            for (String table : new String[] {"rooms", "moves", "games", "game_moves", "game_seats"})
                for (String operation : new String[] {"INSERT", "UPDATE", "DELETE"})
                    statement.executeUpdate("CREATE TRIGGER reject_" + table + "_" + operation + " BEFORE " + operation
                            + " ON " + table + " BEGIN SELECT RAISE(ABORT, 'Queries must not write'); END");
        }
        recordMatch(original, repository.createdAt(original.code()));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
             var statement = connection.createStatement()) {
            for (String operation : new String[] {"INSERT", "UPDATE", "DELETE"})
                statement.executeUpdate("CREATE TRIGGER reject_match_" + operation + " BEFORE " + operation
                        + " ON match_catalog BEGIN SELECT RAISE(ABORT, 'Queries must not write'); END");
        }

        var response = query("abc123");

        assertEquals(200, response.statusCode());
        var match = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("ABC123", match.get("code").getAsString());
        assertEquals(GAME_ID, match.get("gameId").getAsString());
        assertEquals("2025-03-04T05:06:07Z", match.get("createdAt").getAsString());
        assertEquals("Recorded Alice", match.getAsJsonObject("white").get("name").getAsString());
        assertEquals("Recorded Bob", match.getAsJsonObject("black").get("name").getAsString());
        assertEquals("White", match.get("turn").getAsString());
        assertEquals(2, match.get("moveCount").getAsInt());
        assertFalse(match.has("moves"));
        assertFalse(match.has("pieces"));
        assertFalse(match.has("token"));
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(original, repository.findByCode("ABC123").orElseThrow());
    }

    @Test void aWaitingMatchIsReturnedWithoutInventingAnOpponentOrMoves() throws Exception {
        repository.save(Room.create("WAIT01", new User("creator", "Original creator")));

        var response = query("WAIT01");

        assertEquals(200, response.statusCode());
        var match = JsonParser.parseString(response.body()).getAsJsonObject();
        assertTrue(match.get("createdAt").isJsonNull());
        assertTrue(match.get("black").isJsonNull());
        assertEquals(0, match.get("moveCount").getAsInt());
        assertTrue(repository.findByCode("WAIT01").orElseThrow().game().moves().isEmpty());
    }

    @Test void readsGameStateAndAssignedSeatsByUuidIndependentlyOfRoomMetadata() throws Exception {
        var white = new User(original.white().id(), "First Alice");
        var black = new User(original.black().id(), "First Bob");
        new SqliteMatchCatalog(creationDatabasePath()).record(new RecordedMatch(
                "CATALOG01", GAME_ID, white, black, repository.createdAt(original.code())));
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate("""
                    UPDATE rooms SET white_id = 'different-player', white_name = '', black_name = '' WHERE code = 'ABC123'
                    """));
        }

        assertTrue(repository.findByCode("CATALOG01").isEmpty());
        var response = query("CATALOG01");
        assertEquals(200, response.statusCode());
        var match = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("CATALOG01", match.get("code").getAsString());
        assertEquals(GAME_ID, match.get("gameId").getAsString());
        assertEquals(white.name(), match.getAsJsonObject("white").get("name").getAsString());
        assertEquals(black.name(), match.getAsJsonObject("black").get("name").getAsString());
        assertEquals(original.game().moves().size(), match.get("moveCount").getAsInt());
        assertEquals(original.game().turn().name(), match.get("turn").getAsString());
        assertEquals(GameWithSeats.from(original), repository.findByGameId(GAME_ID).orElseThrow());
    }

    @Test void thePrivateGameReadRequiresTheCoordinatorAndReturnsOnlySeatsAndMoves() throws Exception {
        String path = "/internal/games/" + GAME_ID;
        assertEquals(401, sendHistory(source.uri().resolve(path), null).statusCode());
        assertEquals(401, sendHistory(source.uri().resolve(path), GATEWAY_TOKEN).statusCode());
        assertEquals(400, sendHistory(source.uri().resolve("/internal/games/ABC123"), COORDINATOR_TOKEN).statusCode());
        assertEquals(404, sendHistory(source.uri().resolve("/internal/games/00000000-0000-0000-0000-000000000000"),
                COORDINATOR_TOKEN).statusCode());

        var response = sendHistory(source.uri().resolve(path), COORDINATOR_TOKEN);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        var game = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(java.util.Set.of("id", "whiteId", "blackId", "moves"), game.keySet());
        assertEquals(GAME_ID, game.get("id").getAsString());
        assertEquals(original.white().id(), game.get("whiteId").getAsString());
        assertEquals(original.black().id(), game.get("blackId").getAsString());
        assertEquals(original.game().moves().size(), game.getAsJsonArray("moves").size());
        assertEquals(original, repository.findByCode(original.code()).orElseThrow());
    }

    @Test void aSeatStillMissingFromTheCatalogReturns503UntilRecorded() throws Exception {
        var date = repository.createdAt(original.code());
        var catalog = new SqliteMatchCatalog(creationDatabasePath());
        catalog.record(new RecordedMatch(original.code(), original.game().id(), original.white(), null, date));

        assertEquals(503, query(original.code()).statusCode());
        assertNull(catalog.findByCode(original.code()).orElseThrow().black());
        assertEquals(original, repository.findByCode(original.code()).orElseThrow());

        recordMatch(original, date);
        assertEquals(200, query(original.code()).statusCode());
    }

    @Test void missingMatchesInvalidInputAndUnsupportedWritesNeverChangeExistingGames() throws Exception {
        assertEquals(404, query("MISSING").statusCode());
        assertEquals(400, query("A".repeat(31)).statusCode());
        for (String method : new String[] {"POST", "PUT", "DELETE"}) {
            var rejected = client.send(HttpRequest.newBuilder(matches.uri().resolve("/matches/ABC123"))
                    .method(method, HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, rejected.statusCode());
            assertEquals("GET", rejected.headers().firstValue("Allow").orElseThrow());
            assertTrue(JsonParser.parseString(rejected.body()).getAsJsonObject().has("message"));
        }
        assertTrue(repository.findByCode("MISSING").isEmpty());
        assertEquals(original, repository.findByCode("ABC123").orElseThrow());
    }

    @Test void anUnavailableGameSourceReturns503AndCanRecoverWithoutAStoredMatchCopy() throws Exception {
        source.close();
        assertEquals(503, query("ABC123").statusCode());
        matches.close();
        games.close();
        repository = new SqliteRoomRepository(new SqliteDatabase(directory.resolve("rooms.sqlite")));
        startServices();

        assertEquals(200, query("ABC123").statusCode());
        assertEquals(original, repository.findByCode("ABC123").orElseThrow());
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
             var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT code FROM match_catalog")) {
            assertFalse(row.next());
        }
    }

    @Test void anInconsistentOrUnreadableCatalogReturns503() throws Exception {
        new SqliteMatchCatalog(creationDatabasePath()).record(new RecordedMatch(
                original.code(), "unrelated-game", original.white(), original.black(), repository.createdAt(original.code())));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
             var statement = connection.createStatement()) {
            assertEquals(503, query("ABC123").statusCode());
            statement.executeUpdate("DROP TABLE match_catalog");
            assertEquals(503, query("ABC123").statusCode());
        }
        assertEquals(original, repository.findByCode("ABC123").orElseThrow());
    }

    @Test void theTrustedGatewayCanListBothSeatsByPlayerIdWhileGameServiceIsOffline() throws Exception {
        recordMatch(Room.create("OLDER", new User("alice", "Older name")), Instant.parse("2024-01-02T03:04:05Z"));
        recordMatch(Room.create("NEWER", new User("carol", "Recorded Carol")).join(new User("alice", "Newer name")),
                Instant.parse("2026-01-02T03:04:05Z"));
        recordMatch(Room.create("UNRELATED", new User("different-alice", "Recorded Alice")), Instant.parse("2025-01-02T03:04:05Z"));
        recordMatch(original, Instant.parse("2025-01-02T03:04:05Z"));
        source.close();
        source = null;
        var catalog = new SqliteMatchCatalog(creationDatabasePath());
        var queries = new InternalMatchQueriesHandler(GATEWAY_TOKEN, new ListPlayerMatchesUseCase(catalog), catalog);
        try (var server = new MatchesHttpServer(0, matchQueries(), null, queries)) {
            server.start();
            var path = "/internal/players/alice/matches";
            assertEquals(404, sendHistory(matches.uri().resolve(path), null).statusCode());
            assertEquals(401, sendHistory(server.uri().resolve(path), null).statusCode());
            assertEquals(401, sendHistory(server.uri().resolve(path), COORDINATOR_TOKEN).statusCode());

            var response = sendHistory(server.uri().resolve(path), GATEWAY_TOKEN);
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            var entries = JsonParser.parseString(response.body()).getAsJsonArray();
            assertEquals(3, entries.size());
            var latest = entries.get(0).getAsJsonObject();
            assertEquals("NEWER", latest.get("code").getAsString());
            assertEquals("2026-01-02T03:04:05Z", latest.get("createdAt").getAsString());
            assertEquals("Newer name", latest.getAsJsonObject("black").get("name").getAsString());
            var played = entries.get(1).getAsJsonObject();
            assertEquals(GAME_ID, played.get("gameId").getAsString());
            assertFalse(played.has("moves"));
            assertEquals("OLDER", entries.get(2).getAsJsonObject().get("code").getAsString());
            assertTrue(entries.get(2).getAsJsonObject().get("black").isJsonNull());

            var empty = sendHistory(server.uri().resolve("/internal/players/unknown/matches"), GATEWAY_TOKEN);
            assertEquals(200, empty.statusCode());
            assertEquals("[]", empty.body());
        }
    }

    @Test void theTrustedGatewayCanReadTheCatalogByRoomCodeWhileGameServiceIsOffline() throws Exception {
        Instant createdAt = Instant.parse("2025-01-02T03:04:05Z");
        recordMatch(original, createdAt);
        recordMatch(Room.create("WAITING", new User("carol", "Recorded Carol")), createdAt);
        source.close();
        source = null;
        var catalog = new SqliteMatchCatalog(creationDatabasePath());
        var queries = new InternalMatchQueriesHandler(GATEWAY_TOKEN, new ListPlayerMatchesUseCase(catalog), catalog);
        try (var server = new MatchesHttpServer(0, matchQueries(), null, queries)) {
            server.start();
            URI path = server.uri().resolve("/internal/match-catalog/ABC123");
            assertEquals(404, sendHistory(matches.uri().resolve(path.getPath()), GATEWAY_TOKEN).statusCode());
            assertEquals(401, sendHistory(path, null).statusCode());
            assertEquals(401, sendHistory(path, COORDINATOR_TOKEN).statusCode());
            assertEquals(400, sendHistory(server.uri().resolve("/internal/match-catalog/abc123"), GATEWAY_TOKEN).statusCode());
            assertEquals(404, sendHistory(server.uri().resolve("/internal/match-catalog/MISSING"), GATEWAY_TOKEN).statusCode());

            var response = sendHistory(path, GATEWAY_TOKEN);
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            var match = JsonParser.parseString(response.body()).getAsJsonObject();
            assertEquals("ABC123", match.get("code").getAsString());
            assertEquals(GAME_ID, match.get("gameId").getAsString());
            assertEquals(createdAt.toString(), match.get("createdAt").getAsString());
            assertEquals(original.white().name(), match.getAsJsonObject("white").get("name").getAsString());
            assertEquals(original.black().name(), match.getAsJsonObject("black").get("name").getAsString());
            assertFalse(match.has("moves"));

            var waiting = sendHistory(server.uri().resolve("/internal/match-catalog/WAITING"), GATEWAY_TOKEN);
            assertEquals(200, waiting.statusCode());
            assertTrue(JsonParser.parseString(waiting.body()).getAsJsonObject().get("black").isJsonNull());
        }
    }

    private HttpResponse<String> sendHistory(URI endpoint, String token) throws Exception {
        var request = HttpRequest.newBuilder(endpoint).header("Cookie", "regalia=untrusted-cookie");
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void creationAndSeatAssignmentCanBeRetriedWithoutALocalRoomOrLostMoves() {
        var creator = new User("creator-id", "Recorded Álix");
        var reservation = MatchCreation.pending("creation-1", "NEW001", creator);
        try (var unavailable = new HttpGameCommands(source.uri(), "test-matches-invalid-key-0123456789")) {
            assertThrows(IllegalStateException.class, () -> unavailable.createOnce(reservation));
            assertTrue(repository.findByCode("NEW001").isEmpty());
        }
        try (var creations = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN)) {
            var initial = creations.createOnce(reservation);
            assertEquals("NEW001", initial.code());
            assertEquals(reservation.requestedGameId().toString(), initial.gameId());
            assertEquals(creator, initial.white());
            var black = new User("opponent", "Opponent");
            creations.assignBlack(initial, black);
            var waiting = repository.findByGameId(initial.gameId()).orElseThrow();
            var played = waiting.move(creator.id(), new Move(Square.at("e2"), Square.at("e4")));
            assertTrue(repository.saveGameIfCurrent(waiting, played));
            creations.assignBlack(initial, black);
            assertThrows(IllegalArgumentException.class, () -> creations.assignBlack(initial, new User("third", "Third")));
            var replay = creations.createOnce(reservation);
            assertEquals(initial, replay);
            assertThrows(GameCreator.CreationConflict.class, () -> creations.createOnce(
                    MatchCreation.pending("creation-1", "NEW002", creator)));
            var conflicting = MatchCreation.pending("creation-2", original.code(), creator);
            assertThrows(GameCreator.CreationConflict.class, () -> creations.createOnce(conflicting));
            assertTrue(repository.findByGameId(conflicting.requestedGameId().toString()).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> repository.save(Room.create(initial.code(), creator)));
            assertTrue(repository.findByCode("NEW001").isEmpty());
            assertTrue(repository.findByCode("NEW002").isEmpty());
            assertEquals(played, repository.findByGameId(initial.gameId()).orElseThrow().game());
            assertEquals(black.id(), repository.findByGameId(initial.gameId()).orElseThrow().blackId());
            assertEquals(original, repository.findByCode(original.code()).orElseThrow());
        }
    }

    @Test void theMatchBoundaryAcceptsAnActorFromTheTrustedGatewayAndConfirmsTheSameGameOnRetry() throws Exception {
        try (var creator = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN);
             var coordinator = startCoordinator(creator)) {
            var first = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
            assertEquals(201, first.statusCode());
            var result = JsonParser.parseString(first.body()).getAsJsonObject();
            assertEquals("NEW003", result.get("code").getAsString());
            String id = result.get("gameId").getAsString();
            var game = repository.findByGameId(id).orElseThrow();
            var room = new SqliteMatchCatalog(creationDatabasePath()).findByCode("NEW003").orElseThrow();
            assertEquals(id, room.gameId());
            assertEquals(MATCH_CREATOR, room.white());
            assertEquals(MATCH_CREATOR.id(), game.whiteId());
            assertEquals(first.body(), sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST).body());
            assertEquals(409, sendCreation(coordinator.uri(), GATEWAY_TOKEN,
                    CREATION_REQUEST.replace("verified-player", "another-player")).statusCode());
            assertEquals(game, repository.findByGameId(id).orElseThrow());
            assertTrue(repository.findByCode("NEW003").isEmpty());
            assertTrue(first.headers().firstValue("Set-Cookie").isEmpty());
            assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
        }
    }

    @Test void aLostGameConfirmationCanBeRecoveredAfterRestartingTheCoordinator() throws Exception {
        try (var creator = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN)) {
            try (var coordinator = startCoordinator(reservation -> {
                assertEquals("gateway-creation-1", reservation.operationKey());
                assertEquals(reservation, openCreationStore().reserve(reservation.operationKey(), reservation.code(), reservation.creator()));
                creator.createOnce(reservation);
                throw new IllegalStateException("Game reply was lost after committing.");
            })) {
                var uncertain = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
                assertEquals(503, uncertain.statusCode());
                assertFalse(openCreationStore().reserve("gateway-creation-1", "NEW003", MATCH_CREATOR).isConfirmed());
                assertEquals(409, sendCreation(coordinator.uri(), GATEWAY_TOKEN,
                        CREATION_REQUEST.replace("gateway-creation-1", "other-key")).statusCode());
            }

            var pending = openCreationStore().reserve("gateway-creation-1", "NEW003", MATCH_CREATOR);
            String gameId = pending.requestedGameId().toString();
            var originalGame = repository.findByGameId(gameId).orElseThrow();
            assertEquals(MATCH_CREATOR.id(), originalGame.whiteId());
            try (var restarted = startCoordinator(creator)) {
                var recovered = sendCreation(restarted.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
                assertEquals(201, recovered.statusCode());
                assertEquals(gameId, JsonParser.parseString(recovered.body()).getAsJsonObject().get("gameId").getAsString());
                assertEquals(originalGame, repository.findByGameId(gameId).orElseThrow());
                assertTrue(repository.findByCode("NEW003").isEmpty());
                assertEquals(gameId, openCreationStore().reserve("gateway-creation-1", "NEW003", MATCH_CREATOR).gameId());
            }
        }
        try (var restarted = startCoordinator(reservation -> {
            throw new AssertionError("The confirmed reservation must be returned without a new request.");
        })) {
            assertEquals(201, sendCreation(restarted.uri(), GATEWAY_TOKEN, CREATION_REQUEST).statusCode());
        }
    }

    @Test void definitiveGameRejectionReleasesTheCodeAndSurvivesACoordinatorRestart() throws Exception {
        try (var creator = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN)) {
            String existingId = creator.createOnce(MatchCreation.pending("gateway-creation-1", "OTHER", MATCH_CREATOR)).gameId();
            var existing = repository.findByGameId(existingId).orElseThrow();
            String rejection;
            try (var coordinator = startCoordinator(creator)) {
                var response = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
                assertEquals(409, response.statusCode());
                rejection = response.body();
                assertTrue(repository.findByCode("NEW003").isEmpty());
            }

            try (var restarted = startCoordinator(reservation -> {
                assertEquals("new-operation-key", reservation.operationKey());
                return creator.createOnce(reservation);
            })) {
                var repeated = sendCreation(restarted.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
                assertEquals(409, repeated.statusCode());
                assertEquals(rejection, repeated.body());
                var next = sendCreation(restarted.uri(), GATEWAY_TOKEN,
                        CREATION_REQUEST.replace("gateway-creation-1", "new-operation-key"));
                assertEquals(201, next.statusCode());
                String gameId = JsonParser.parseString(next.body()).getAsJsonObject().get("gameId").getAsString();
                assertEquals(MATCH_CREATOR.id(), repository.findByGameId(gameId).orElseThrow().whiteId());
                assertTrue(repository.findByCode("NEW003").isEmpty());
                assertEquals(existing, repository.findByGameId(existingId).orElseThrow());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPendingRequestFromBeforeTheUpgradeRecoversItsGameUnderTheOriginalIdentifier(boolean reservedUuid) throws Exception {
        UUID requestedId = reservedUuid ? UUID.randomUUID() : null;
        var reservation = new MatchCreation("gateway-creation-1", "NEW003", MATCH_CREATOR, requestedId, null);
        try (var creator = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN);
             var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
             var insert = connection.prepareStatement("""
                     INSERT INTO match_creations (operation_key, code, creator_id, creator_name, requested_game_id) VALUES (?, ?, ?, ?, ?)
                     """)) {
            var original = creator.createOnce(reservation);
            assertEquals(reservedUuid ? requestedId.toString() : "NEW003", original.gameId());
            insert.setString(1, reservation.operationKey());
            insert.setString(2, reservation.code());
            insert.setString(3, reservation.creator().id());
            insert.setString(4, reservation.creator().name());
            insert.setString(5, reservedUuid ? requestedId.toString() : null);
            assertEquals(1, insert.executeUpdate());

            try (var coordinator = startCoordinator(creator)) {
                var recovered = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
                assertEquals(201, recovered.statusCode());
                assertEquals(original.gameId(),
                        JsonParser.parseString(recovered.body()).getAsJsonObject().get("gameId").getAsString());
                assertEquals(original.gameId(), repository.findByCode(original.code()).orElseThrow().game().id());
            }
        }
    }

    @Test void aCatalogWriteFailureRollsBackConfirmationAndCanBeRetried() throws Exception {
        try (var creator = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN);
             var coordinator = startCoordinator(creator);
             var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER fail_catalog AFTER INSERT ON match_catalog
                    BEGIN SELECT RAISE(ABORT, 'Catalog write failed'); END
                    """);
            var uncertain = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
            assertEquals(503, uncertain.statusCode());
            assertTrue(uncertain.body().contains("Retry the same request"));
            assertFalse(uncertain.body().contains("Catalog write failed"));
            var pending = openCreationStore().reserve("gateway-creation-1", "NEW003", MATCH_CREATOR);
            assertFalse(pending.isConfirmed());
            String gameId = pending.requestedGameId().toString();
            var created = repository.findByGameId(gameId).orElseThrow();
            try (var row = statement.executeQuery("SELECT code FROM match_catalog")) { assertFalse(row.next()); }
            statement.executeUpdate("DROP TRIGGER fail_catalog");

            var recovered = sendCreation(coordinator.uri(), GATEWAY_TOKEN, CREATION_REQUEST);
            assertEquals(201, recovered.statusCode());
            assertEquals(created, repository.findByGameId(gameId).orElseThrow());
            assertTrue(repository.findByCode("NEW003").isEmpty());
            assertEquals(created.game().id(), openCreationStore().reserve("gateway-creation-1", "NEW003", MATCH_CREATOR).gameId());
            try (var row = statement.executeQuery("SELECT * FROM match_catalog WHERE code = 'NEW003'")) {
                assertTrue(row.next());
                assertEquals(created.game().id(), row.getString("game_id"));
                assertEquals(MATCH_CREATOR.name(), row.getString("white_name"));
                assertNull(row.getString("black_id"));
                assertEquals(pending.reservedAt(), Instant.parse(row.getString("created_at").replace(' ', 'T') + "Z"));
            }
        }
    }

    @Test void browserCredentialsAndTheReverseServiceCredentialCannotAssertAnActor() throws Exception {
        assertEquals(404, sendCreation(matches.uri(), GATEWAY_TOKEN, CREATION_REQUEST).statusCode());
        try (var coordinator = startCoordinator(reservation -> {
            throw new AssertionError("An unauthorized or invalid request reached the game creator.");
        })) {
            var unauthenticated = sendCreation(coordinator.uri(), null, CREATION_REQUEST);
            assertEquals(401, unauthenticated.statusCode());
            assertEquals("Bearer realm=\"game-gateway\"", unauthenticated.headers().firstValue("WWW-Authenticate").orElseThrow());
            assertEquals(401, sendCreation(coordinator.uri(), COORDINATOR_TOKEN, CREATION_REQUEST).statusCode());
            assertEquals(401, sendCreation(coordinator.uri(), null, "{").statusCode());
            assertEquals(400, sendCreation(coordinator.uri(), GATEWAY_TOKEN,
                    CREATION_REQUEST.replace("\"verified-player\"", "123")).statusCode());
            assertEquals(400, sendCreation(coordinator.uri(), GATEWAY_TOKEN, "{").statusCode());
            assertTrue(repository.findByCode("NEW003").isEmpty());
        }
    }

    private MatchesHttpServer startCoordinator(GameCreator creator) {
        var create = new CreateMatchUseCase(openCreationStore(), creator);
        var coordinator = new MatchesHttpServer(0, matchQueries(),
                new InternalMatchCommandsHandler(GATEWAY_TOKEN, create));
        coordinator.start();
        return coordinator;
    }

    @Test void internalEntryAuthenticatesTheGatewayAndUpdatesTheWaitingMatchWithTheSavedParticipant() throws Exception {
        var waiting = Room.create("JOIN01", MATCH_CREATOR);
        repository.save(waiting);
        try (var connection = database.openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE rooms SET created_at = '2025-03-04 05:06:07' WHERE code = 'JOIN01'");
        }
        recordMatch(waiting, repository.createdAt(waiting.code()));
        var enter = new SqliteMatchCatalog(creationDatabasePath());
        try (var commands = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN);
             var coordinator = new MatchesHttpServer(0, matchQueries(), new InternalMatchCommandsHandler(
                     GATEWAY_TOKEN, new CreateMatchUseCase(openCreationStore(), commands), new EnterMatchUseCase(commands, commands, enter)))) {
            coordinator.start();
            var endpoint = coordinator.uri().resolve("/internal/matches/participants");
            String body = """
                    {"code":" join01 ","playerId":"opponent","name":"Recorded Bob"}
                    """;
            var request = HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            assertEquals(401, client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(waiting, repository.findByCode("JOIN01").orElseThrow());
            request.header("Authorization", "Bearer " + GATEWAY_TOKEN);
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
                 var statement = connection.createStatement()) {
                statement.executeUpdate("""
                        CREATE TRIGGER reject_catalog_entry BEFORE UPDATE ON match_catalog
                        BEGIN SELECT RAISE(ABORT, 'Catalog unavailable'); END
                        """);
                assertEquals(503, client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
                assertEquals(new User("opponent", "Recorded Bob"), repository.findByCode("JOIN01").orElseThrow().black());
                statement.executeUpdate("DROP TRIGGER reject_catalog_entry");
            }
            var replay = request.POST(HttpRequest.BodyPublishers.ofString(body.replace("Recorded Bob", "New profile name")));
            var response = client.send(replay.build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("JOIN01", JsonParser.parseString(response.body()).getAsJsonObject().get("code").getAsString());
            assertEquals(new User("opponent", "Recorded Bob"), repository.findByCode("JOIN01").orElseThrow().black());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + creationDatabasePath());
                 var statement = connection.createStatement();
                 var match = statement.executeQuery("SELECT * FROM match_catalog WHERE code = 'JOIN01'")) {
                assertTrue(match.next());
                assertEquals(waiting.game().id(), match.getString("game_id"));
                assertEquals("opponent", match.getString("black_id"));
                assertEquals("Recorded Bob", match.getString("black_name"));
                assertEquals("2025-03-04 05:06:07", match.getString("created_at"));
            }
        }
    }

    @Test void reservesBlackAcrossCoordinatorRestartsBeforeGameServiceConfirmsEntry() {
        String code = "JOIN02";
        var player = new User("opponent", "Recorded Bob");
        var attempts = new AtomicInteger();
        try (var commands = new HttpGameCommands(source.uri(), COORDINATOR_TOKEN)) {
            var created = new CreateMatchUseCase(openCreationStore(), commands).execute("creation-join02", code, MATCH_CREATOR);
            var catalog = new SqliteMatchCatalog(creationDatabasePath());
            var enter = new EnterMatchUseCase(commands, (match, black) -> {
                attempts.incrementAndGet();
                assertEquals(created.gameId(), match.gameId());
                assertEquals(player, black);
                throw new IllegalStateException("Game service unavailable.");
            }, catalog);
            assertThrows(IllegalStateException.class, () -> enter.execute(code, player));
            assertNull(catalog.findByCode(code).orElseThrow().black());
            assertNull(repository.findByGameId(created.gameId()).orElseThrow().blackId());
            assertThrows(IllegalArgumentException.class, () -> enter.execute(code, new User("other", "Other")));
            assertEquals(1, attempts.get());

            var reopenedCatalog = new SqliteMatchCatalog(creationDatabasePath());
            var recovered = new EnterMatchUseCase(commands, commands, reopenedCatalog)
                    .execute(code, new User(player.id(), "Changed profile"));
            assertEquals(player, recovered.black());
            assertEquals(recovered, reopenedCatalog.findByCode(code).orElseThrow());
            assertEquals(player.id(), repository.findByGameId(created.gameId()).orElseThrow().blackId());
            assertTrue(repository.findByCode(code).isEmpty());
        }
    }

    private Path creationDatabasePath() { return directory.resolve("matches.sqlite"); }

    private void recordMatch(Room room, Instant createdAt) {
        new SqliteMatchCatalog(creationDatabasePath()).record(
                new RecordedMatch(room.code(), room.game().id(), room.white(), room.black(), createdAt));
    }

    private GetMatchUseCase matchQueries() {
        return new GetMatchUseCase(games, new SqliteMatchCatalog(creationDatabasePath()));
    }

    private SqliteMatchCreationStore openCreationStore() {
        var creations = new SqliteMatchCreationStore(creationDatabasePath());
        creations.initializeSchema();
        return creations;
    }

    private HttpResponse<String> sendCreation(URI coordinator, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(coordinator.resolve("/internal/matches"))
                .header("Content-Type", "application/json")
                .header("Cookie", "regalia=browser-session; regalia-account=browser-token")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void mainRunsTheReadQueryInAnIndependentJavaProcess() throws Exception {
        Path output = directory.resolve("matches-main.log");
        String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                Main.class.getName(), "0", source.uri().toString())
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            var address = Pattern.compile("Matches service: (http://127\\.0\\.0\\.1:[0-9]+)");
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            URI origin = null;
            while (System.nanoTime() < deadline && process.isAlive()) {
                var match = address.matcher(Files.readString(output, StandardCharsets.UTF_8));
                if (match.find()) {
                    origin = URI.create(match.group(1));
                    break;
                }
                Thread.sleep(50);
            }
            assertNotNull(origin, () -> "Matches Main did not start: " + readProcessOutput(output));
            var response = client.send(HttpRequest.newBuilder(origin.resolve("/matches/ABC123")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals(2, JsonParser.parseString(response.body()).getAsJsonObject().get("moveCount").getAsInt());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            assertEquals(original, repository.findByCode("ABC123").orElseThrow());
        } finally {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            }
        }
    }

    private String readProcessOutput(Path output) {
        try { return Files.readString(output, StandardCharsets.UTF_8); }
        catch (java.io.IOException exception) { return exception.getMessage(); }
    }

    private static final class UnusedAccountServices implements AccountAuthentication, AccountRegistration {
        @Override public Grant login(String username, String password) { throw new AssertionError(); }
        @Override public Identity resume(String token) { throw new AssertionError(); }
        @Override public void logout(String token) { throw new AssertionError(); }
        @Override public boolean hasAccount(String playerId) { throw new AssertionError(); }
        @Override public String register(String credential, String username, String password) { throw new AssertionError(); }
        @Override public String deactivate(String token, String password) { throw new AssertionError(); }
    }
}
