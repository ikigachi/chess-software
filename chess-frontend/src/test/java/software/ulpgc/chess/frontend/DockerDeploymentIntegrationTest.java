package software.ulpgc.chess.frontend;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "regalia.docker.tests", matches = "true")
class DockerDeploymentIntegrationTest {
    private final String projectName = "regalia-test-" + UUID.randomUUID().toString().substring(0, 8);
    private final String coordinatorToken = UUID.randomUUID().toString();
    private final String gatewayToken = UUID.randomUUID().toString();
    private final String sessionKey = generateBrowserSessionKey();
    private Path repositoryRoot;
    private Path logDirectory;
    private URI origin;
    private int commandNumber;

    @BeforeAll void startIsolatedDeployment() throws Exception {
        repositoryRoot = findRepositoryRoot();
        logDirectory = Files.createTempDirectory(repositoryRoot.resolve("chess-frontend/target"), "docker-check-");
        try (var socket = new ServerSocket(0)) {
            origin = URI.create("http://127.0.0.1:" + socket.getLocalPort());
        }
        runCompose("up", "-d", "--build");
        runCompose("exec", "-T", "nginx", "nginx", "-t");
        awaitGameService();
        awaitAuthenticationService();
    }

    @AfterAll void stopIsolatedDeployment() throws Exception {
        if (origin == null) return;
        try {
            runCompose("logs", "--no-color");
        } finally {
            runCompose("down", "--volumes");
        }
    }

    @Test void runsStockfishInsideTheGameServiceContainer() throws Exception {
        Path log = runCompose("exec", "-T", "game-service", "sh", "-c",
                "exec \"$REGALIA_STOCKFISH_PATH\" go depth 1");
        String output = Files.readString(log);
        assertTrue(output.lines().anyMatch(line -> line.startsWith("Stockfish 19 ")), output);
        assertTrue(output.lines().anyMatch(line -> line.matches("bestmove [a-h][1-8][a-h][1-8]( .*)?")), output);
    }

    @Test void consulRegistersJavaServicesAndDetectsAnInstanceGoingDownAndReturning() throws Exception {
        awaitConsulChecks(List.of("game-service", "player-service", "register-service",
                "authentication-service", "matches-service"), "passing");
        try (var browser = newBrowser()) {
            assertEquals(404, send(browser, "/health", "GET", null).statusCode());
        }

        runCompose("stop", "matches-service");
        try {
            awaitConsulChecks(List.of("matches-service"), "critical");
        } finally {
            runCompose("start", "matches-service");
        }
        awaitConsulChecks(List.of("matches-service"), "passing");
    }

    @Test void registersNewReplicasAndRecoversAfterRestartingConsulWithoutRestartingNginx() throws Exception {
        var replicas = List.of("game-service", "game-service-replica", "matches-service", "matches-service-replica");
        String extraGame = projectName + "-extra-game";
        try {
            runCompose(true, "up", "-d");
            runCompose("exec", "-T", "nginx", "nginx", "-t");
            awaitConsulChecks(replicas, "passing");
            awaitGameService();
            String nginx = nginxStartIdentity();
            try (var browser = newBrowser(); var opponent = newBrowser()) {
                var session = loadState(browser);
                String whiteToken = session.get("token").getAsString();
                String blackToken = loadState(opponent).get("token").getAsString();
                String code = "REPL01";
                var creation = Map.of("name", "Replica test", "code", code,
                        "operationKey", UUID.randomUUID().toString(), "token", whiteToken);
                var created = readJsonResponse(awaitCoordinatedCreation(browser, creation), 201);
                joinRoom(opponent, code, blackToken, "Replica opponent");
                var firstTurn = recordMove(browser, code, whiteToken, "e2", "e4");
                var viewer = loadState(browser).get("viewer");
                runCompose(true, "run", "-d", "--rm", "--no-deps", "--name", extraGame,
                        "-e", "REGALIA_CONSUL_INSTANCE=" + extraGame, "game-service");
                try {
                    awaitConsulChecks(List.of(extraGame), "passing");
                    runCompose(true, "stop", "game-service", "game-service-replica", "matches-service");
                    var recovered = awaitProxyRead(browser, "/api/state");
                    assertEquals(viewer, recovered.get("viewer"));
                    assertEquals(firstTurn.get("room"), recovered.get("room"));
                    assertEquals(firstTurn.get("room"), awaitProxyRead(opponent, "/api/state").get("room"));
                    var secondTurn = recordMove(opponent, code, blackToken, "e7", "e5");
                    assertEquals(created.get("id"), secondTurn.get("id"));
                    assertEquals(2, secondTurn.getAsJsonObject("room").getAsJsonArray("moves").size());
                    runCompose(true, "start", "game-service", "game-service-replica", "matches-service");
                    awaitConsulChecks(replicas, "passing");

                    runCompose("restart", "consul");
                    awaitConsulChecks(replicas, "passing");
                    awaitConsulChecks(List.of(extraGame), "passing");

                    runCompose("exec", "-T", "consul", "sh", "-c",
                            "consul services deregister -id=game-service-replica && "
                                    + "consul services deregister -id=matches-service-replica");
                    awaitConsulChecks(replicas, "passing");
                    var state = awaitProxyRead(browser, "/api/state");
                    assertEquals(viewer, state.get("viewer"));
                    assertEquals(secondTurn.get("room"), state.get("room"));
                    var replay = readJsonResponse(awaitCoordinatedCreation(browser, creation), 201);
                    assertEquals(created.get("id"), replay.get("id"));
                    assertEquals(secondTurn.get("room"), replay.get("room"));
                    assertEquals(nginx, nginxStartIdentity());
                } finally {
                    runDocker(List.of("docker", "stop", extraGame));
                }
            }
        } finally {
            runCompose("up", "-d", "--remove-orphans");
            awaitGameService();
            awaitAuthenticationService();
        }
    }

    private String nginxStartIdentity() throws Exception {
        return Files.readString(runCompose("exec", "-T", "nginx", "sh", "-c",
                "hostname && awk '{ print $22 }' /proc/1/stat")).strip();
    }

    private void awaitConsulChecks(List<String> services, String status) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        do {
            Path output = runCompose("exec", "-T", "consul", "sh", "-c",
                    "wget -qO- -T 3 http://127.0.0.1:8500/v1/agent/checks || printf '{}'");
            var checks = JsonParser.parseString(Files.readString(output)).getAsJsonObject();
            if (services.stream().allMatch(service -> {
                var check = checks.getAsJsonObject("service:" + service);
                return check != null && status.equals(check.get("Status").getAsString());
            })) return;
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        fail("Consul did not report " + status + " for " + services + ". See " + logDirectory);
    }

    @Test void stockfishPlaysBlackThroughTheProxy() throws Exception {
        try (var browser = newBrowser()) {
            assertTrue(send(browser, "/", "GET", null).body().contains("Play Stockfish"));
            String token = loadState(browser).get("token").getAsString();
            readJsonResponse(sendJson(browser, "/api/stockfish/games/DOCKER-DUEL", "PUT",
                    Map.of("name", "Duel player", "token", token)), 201);
            var after = recordMove(browser, "DOCKER-DUEL", token, "e2", "e4").getAsJsonObject("room");
            assertEquals("Stockfish", after.getAsJsonObject("black").get("name").getAsString());
            assertEquals("White", after.get("turn").getAsString());
            assertEquals(2, after.getAsJsonArray("moves").size());
            assertEquals(after, loadState(browser).getAsJsonObject("room"));
            readJsonResponse(sendJson(browser, "/api/rooms/view", "DELETE", Map.of("token", token)), 200);
            assertEquals(after, joinRoom(browser, "DOCKER-DUEL", token, "Duel player").getAsJsonObject("room"));
        }
    }

    @Test void servesStaticMarkupJavascriptAndAllPieceAssetsWithoutEmbeddingPlayerText() throws Exception {
        try (var browser = newBrowser()) {
            var response = send(browser, "/", "GET", null);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("A game, without haste."));
            assertTrue(response.body().contains("<script type=\"module\" src=\"/main.js\""));
            assertTrue(response.body().contains("id=\"square-template\""));
            assertFalse(response.body().contains("{{"));
            var preview = loadState(browser);
            assertTrue(preview.get("room").isJsonNull());
            assertEquals(32, preview.getAsJsonObject("pieces").size());
            assertEquals("Guest", preview.getAsJsonObject("viewer").get("name").getAsString());
            assertEquals(200, send(browser, "/style.css", "GET", null).statusCode());
            for (String script : List.of("main.js", "app.js", "room-actions.js", "room-api.js")) {
                var javascript = send(browser, "/" + script, "GET", null);
                assertEquals(200, javascript.statusCode());
                assertEquals("application/javascript", javascript.headers().firstValue("Content-Type")
                        .orElseThrow().split(";", 2)[0]);
            }
            for (String color : List.of("white", "black")) {
                for (String piece : List.of("pawn", "rook", "knight", "bishop", "queen", "king")) {
                    var asset = send(browser, "/assets/pieces/" + color + "-" + piece + ".svg", "GET", null);
                    assertEquals(200, asset.statusCode());
                    assertEquals("image/svg+xml", asset.headers().firstValue("Content-Type").orElseThrow().split(";", 2)[0]);
                }
            }
            assertEquals(200, send(browser, "/assets/marble-bust.png", "GET", null).statusCode());
            for (String missing : List.of("/assets/pieces/white-dragon.svg", "/unknown", "/assets/../pom.xml")) {
                assertEquals(404, send(browser, missing, "GET", null).statusCode());
            }
            readJsonResponse(send(browser, "/api/action", "POST", "{}"), 404);
            String name = "A <script>& {{TOKEN}}";
            var created = readJsonResponse(sendJson(browser, "/games", "POST",
                    Map.of("token", preview.get("token").getAsString(), "name", name)), 201);
            assertEquals(name, created.getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
            assertFalse(send(browser, "/", "GET", null).body().contains(name));
        }
    }

    @Test void servesTheFrontendAndPreservesCookiesHeadersAndRejectedRequests() throws Exception {
        try (var browser = newBrowser()) {
            var page = send(browser, "/", "GET", null);
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("Saved profile name"));
            Path web = repositoryRoot.resolve("chess-frontend/src/main/resources/web");
            try (var paths = Files.walk(web)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    String path = "/" + web.relativize(file).toString().replace('\\', '/');
                    assertEquals(200, send(browser, path, "GET", null).statusCode(), path);
                }
            }
            var response = send(browser, "/api/state", "GET", null);
            assertTrue(response.headers().firstValue("Set-Cookie").orElseThrow().contains("HttpOnly"));
            var before = readJsonResponse(response, 200);
            String token = before.get("token").getAsString();
            assertEquals(before.get("viewer"), loadState(browser).get("viewer"));

            var rejected = readJsonResponse(sendJson(browser, "/api/profile", "PUT",
                    Map.of("token", "wrong", "name", "Rejected")), 403);
            assertEquals(token, rejected.get("token").getAsString());
            assertEquals(before, loadState(browser));
            readJsonResponse(send(browser, "/api/profile", "PUT", "{"), 400);
            var wrongMethod = send(browser, "/api/profile", "DELETE", null);
            readJsonResponse(wrongMethod, 405);
            assertEquals("GET, PUT", wrongMethod.headers().firstValue("Allow").orElseThrow());

            String update = encodeJson(Map.of("token", token, "name", "Boundary"));
            String boundary = update + " ".repeat(8192 - update.getBytes(StandardCharsets.UTF_8).length);
            readJsonResponse(send(browser, "/api/profile", "PUT", boundary), 200);
            readJsonResponse(send(browser, "/api/profile", "PUT", boundary + " "), 413);
            assertEquals("Boundary", loadState(browser).getAsJsonObject("viewer").get("name").getAsString());
            assertEquals(404, send(browser, "/players/resolve", "POST", "{}").statusCode());
            assertEquals(404, send(browser, "/README.md", "GET", null).statusCode());
        }
    }

    @Test void playsAndRecoversTheSameGameProfileAndHistoryAfterRecreatingTheJavaContainers() throws Exception {
        try (var white = newBrowser(); var black = newBrowser()) {
            var whiteState = loadState(white);
            var blackState = loadState(black);
            String whiteToken = whiteState.get("token").getAsString();
            String blackToken = blackState.get("token").getAsString();
            assertNotEquals(whiteState.get("viewer"), blackState.get("viewer"));
            var created = sendJson(white, "/games", "POST", Map.of("token", whiteToken, "name", "Historical Alice"));
            String code = readJsonResponse(created, 201).get("id").getAsString();
            assertEquals("/games/" + code, created.headers().firstValue("Location").orElseThrow());
            joinRoom(black, code, blackToken, "Bob");
            recordMove(white, code, whiteToken, "e2", "e4");
            recordMove(black, code, blackToken, "e7", "e5");
            var before = loadState(white);
            var historyEntry = awaitSavedMatch(white);
            assertEquals(historyEntry, awaitSavedMatch(black));
            assertEquals(code, historyEntry.get("code").getAsString());
            assertDoesNotThrow(() -> Instant.parse(historyEntry.get("createdAt").getAsString()));
            assertEquals("Historical Alice", historyEntry.getAsJsonObject("white").get("name").getAsString());
            assertEquals("Bob", historyEntry.getAsJsonObject("black").get("name").getAsString());
            var updated = readJsonResponse(sendJson(white, "/api/profile", "PUT",
                    Map.of("token", whiteToken, "name", "Saved Alice")), 200);
            var after = loadState(white);
            assertEquals(before.get("room"), after.get("room"));
            assertEquals(before.get("pieces"), after.get("pieces"));
            assertEquals(updated.get("profile"), after.get("viewer"));

            runCompose("up", "-d", "--no-deps", "--force-recreate", "player-service", "game-service", "matches-service");
            var restored = awaitProxyRead(white, "/api/state");
            assertEquals(updated.get("profile"), restored.get("viewer"));
            var restoredBlack = awaitProxyRead(black, "/api/state");
            assertEquals(blackState.get("viewer").getAsJsonObject().get("id"), restoredBlack.getAsJsonObject("viewer").get("id"));
            var restoredEntry = awaitSavedMatch(white);
            assertEquals(historyEntry, restoredEntry);
            assertEquals(historyEntry, awaitSavedMatch(black));
            var savedGame = readJsonResponse(send(white, "/games/" + restoredEntry.get("code").getAsString(), "GET", null), 200);
            assertEquals(restoredEntry.get("gameId"), savedGame.get("id"));
            assertEquals(before.get("room"), savedGame.get("room"));
            assertEquals(before.get("pieces"), savedGame.get("pieces"));
            assertEquals(before.get("room"), restored.get("room"));
            assertEquals(whiteToken, restored.get("token").getAsString());
            String restoredToken = restored.get("token").getAsString();
            var reopened = joinRoom(white, code, restoredToken, "Returning Alice");
            assertEquals(before.get("room"), reopened.get("room"));
            assertEquals(before.get("pieces"), reopened.get("pieces"));
            var continued = recordMove(white, code, restoredToken, "g1", "f3");
            assertEquals(3, continued.getAsJsonObject("room").getAsJsonArray("moves").size());
            assertEquals("Historical Alice", continued.getAsJsonObject("room").getAsJsonObject("white").get("name").getAsString());
        }
    }

    @Test void createsAndRetriesTheBrowserRoomThroughMatchesService() throws Exception {
        try (var white = newBrowser(); var black = newBrowser()) {
            var whiteState = loadState(white);
            var blackState = loadState(black);
            String code = "COORD01";
            String key = UUID.randomUUID().toString();
            Map<String, String> creation = Map.of("name", "Coordinated Alice", "code", code, "operationKey", key,
                    "token", whiteState.get("token").getAsString(), "playerId", "untrusted-player");
            runCompose("stop", "matches-service");
            try {
                readJsonResponse(sendJson(white, "/games", "POST", creation), 503);
                assertEquals(whiteState, loadState(white));
                readJsonResponse(send(white, "/games/" + code, "GET", null), 503);
            } finally {
                runCompose("start", "matches-service");
            }

            var created = awaitCoordinatedCreation(white, creation);
            assertEquals("/games/" + code, created.headers().firstValue("Location").orElseThrow());
            var initial = readJsonResponse(created, 201);
            String gameId = initial.get("id").getAsString();
            assertEquals(gameId, UUID.fromString(gameId).toString());
            var room = initial.getAsJsonObject("room");
            assertEquals(code, room.get("code").getAsString());
            assertEquals(whiteState.getAsJsonObject("viewer").get("id"), room.getAsJsonObject("white").get("id"));
            assertEquals(room, loadState(white).get("room"));
            assertEquals(404, send(white, "/internal/matches", "POST", "{}").statusCode());
            assertEquals(404, send(white, "/internal/rooms", "POST", "{}").statusCode());
            assertEquals(404, send(white, "/internal/games/" + gameId, "GET", null).statusCode());
            assertEquals(404, send(white, "/internal/players/alice/matches", "GET", null).statusCode());
            String blackToken = blackState.get("token").getAsString();
            assertEquals(blackState, loadState(black));
            readJsonResponse(sendJson(black, "/games", "POST", Map.of(
                    "name", "Coordinated Alice", "code", code, "operationKey", key, "token", blackToken)), 409);

            joinRoom(black, code, blackToken, "Coordinated Bob");
            var played = recordMove(white, code, whiteState.get("token").getAsString(), "e2", "e4");
            runCompose("up", "-d", "--no-deps", "--force-recreate", "matches-service");
            var recovered = readJsonResponse(awaitCoordinatedCreation(white, creation), 201);
            assertEquals(gameId, recovered.get("id").getAsString());
            assertEquals(played.get("room"), recovered.get("room"));
            assertEquals(1, recovered.getAsJsonObject("room").getAsJsonArray("moves").size());
        }
    }

    @Test void returnsJsonWhenTheGameServiceIsStoppedOrDoesNotRespond() throws Exception {
        try (var browser = newBrowser()) {
            runCompose("stop", "game-service");
            try {
                var failure = readJsonResponse(send(browser, "/api/state", "GET", null), 503);
                assertEquals("Game service is unavailable. Try again shortly.", failure.get("message").getAsString());
                assertEquals(200, send(browser, "/", "GET", null).statusCode());
            } finally {
                runCompose("start", "game-service");
                awaitGameService();
            }
            runCompose("pause", "game-service");
            try {
                readJsonResponse(send(browser, "/api/state", "GET", null), 503);
            } finally {
                runCompose("unpause", "game-service");
                awaitGameService();
            }
        }
    }

    @Test void awardsTheBlackSeatOfACoordinatedRoomOnlyOnce() throws Exception {
        try (var white = newBrowser(); var black = newBrowser(); var challenger = newBrowser();
             var workers = Executors.newFixedThreadPool(2)) {
            var whiteState = loadState(white);
            String whiteToken = whiteState.get("token").getAsString();
            String code = "SEAT01";
            var creation = Map.of("name", "Recorded Alice", "token", whiteToken, "code", code,
                    "operationKey", UUID.randomUUID().toString());
            readJsonResponse(awaitCoordinatedCreation(white, creation), 201);
            var blackState = loadState(black);
            String blackToken = blackState.get("token").getAsString();
            var challengerState = loadState(challenger);
            String challengerToken = challengerState.get("token").getAsString();
            readJsonResponse(sendJoin(black, code, "wrong", "Rejected guest"), 403);
            runCompose("stop", "matches-service");
            try {
                readJsonResponse(send(white, "/games/" + code, "GET", null), 503);
                readJsonResponse(sendJoin(black, code, blackToken, "First guest"), 503);
                assertEquals(blackState, loadState(black));
                readJsonResponse(send(white, "/api/state", "GET", null), 503);
            } finally {
                runCompose("start", "matches-service");
            }

            var first = workers.submit(() -> awaitMatchCommand(black, "/api/rooms/participants",
                    Map.of("code", code.toLowerCase(Locale.ROOT), "token", blackToken, "name", "First guest")));
            var second = workers.submit(() -> awaitMatchCommand(challenger, "/api/rooms/participants",
                    Map.of("code", code, "token", challengerToken, "name", "Second guest")));
            var firstResult = first.get(40, TimeUnit.SECONDS);
            var secondResult = second.get(40, TimeUnit.SECONDS);
            assertEquals(List.of(200, 400), java.util.stream.Stream.of(firstResult.statusCode(), secondResult.statusCode()).sorted().toList());
            boolean firstWon = firstResult.statusCode() == 200;
            var joined = readJsonResponse(firstWon ? firstResult : secondResult, 200);
            var expectedBlack = (firstWon ? blackState : challengerState).getAsJsonObject("viewer").get("id");
            assertEquals(expectedBlack, joined.getAsJsonObject("room").getAsJsonObject("black").get("id"));
            assertEquals("The room already has two players.", readJsonResponse(firstWon ? secondResult : firstResult, 400)
                    .get("message").getAsString());
            assertEquals(firstWon ? challengerState : blackState, loadState(firstWon ? challenger : black));

            var played = recordMove(white, code, whiteToken, "e2", "e4");
            var seatedPlayer = firstWon ? black : challenger;
            String seatedToken = firstWon ? blackToken : challengerToken;
            var cleared = readJsonResponse(sendJson(seatedPlayer, "/api/rooms/view", "DELETE", Map.of("token", seatedToken)), 200);
            assertTrue(cleared.get("room").isJsonNull());
            assertFalse(loadState(white).getAsJsonObject("presence").get("blackConnected").getAsBoolean());
            var reentered = joinRoom(seatedPlayer, code, seatedToken, "A new name");
            assertEquals(played.get("room"), reentered.get("room"));
            assertEquals(404, send(white, "/internal/rooms/participants", "POST", "{}").statusCode());
            assertEquals(404, send(white, "/internal/matches/participants", "POST", "{}").statusCode());
        }
    }

    @Test void authenticatesAcrossContainersAndBlocksTheAccountAfterDeactivationWithoutChangingHistory() throws Exception {
        try (var white = newBrowser(); var black = newBrowser(); var anotherBrowser = newBrowser()) {
            var initial = loadState(white);
            String initialToken = initial.get("token").getAsString();
            String playerId = initial.getAsJsonObject("viewer").get("id").getAsString();
            String code = readJsonResponse(sendJson(white, "/games", "POST", Map.of("token", initialToken,
                    "name", "Historical account Alice")), 201).get("id").getAsString();
            var blackState = loadState(black);
            joinRoom(black, code, blackState.get("token").getAsString(), "Account opponent");
            String username = "account-" + UUID.randomUUID().toString().substring(0, 8);
            String password = "white knight on e4";
            var registered = readJsonResponse(sendJson(white, "/api/accounts", "POST", Map.of(
                    "token", initialToken, "username", username, "password", password)), 201);
            assertTrue(registered.get("requiresLogin").getAsBoolean());
            readJsonResponse(send(white, "/api/state", "GET", null), 401);
            readJsonResponse(send(white, "/api/matches", "GET", null), 401);
            readJsonResponse(send(anotherBrowser, "/api/matches", "GET", null), 401);
            var loginResponse = sendJson(white, "/api/session", "POST", Map.of(
                    "token", initialToken, "username", username, "password", password));
            var signedIn = readJsonResponse(loginResponse, 201);
            assertTrue(signedIn.get("authenticated").getAsBoolean());
            assertEquals(playerId, signedIn.getAsJsonObject("viewer").get("id").getAsString());
            assertTrue(loginResponse.headers().allValues("Set-Cookie").stream().allMatch(cookie ->
                    cookie.contains("HttpOnly") && cookie.contains("SameSite=Lax")));
            assertDoesNotThrow(() -> UUID.fromString(signedIn.get("token").getAsString()));
            assertFalse(loginResponse.body().contains(password));
            String token = signedIn.get("token").getAsString();
            readJsonResponse(sendJson(white, "/api/profile", "PUT", Map.of("token", token, "name", "Account Alice")), 200);
            recordMove(white, code, token, "e2", "e4");
            recordMove(black, code, blackState.get("token").getAsString(), "e7", "e5");

            var challenge = readJsonResponse(send(anotherBrowser, "/api/session", "GET", null), 200);
            var otherAccount = readJsonResponse(sendJson(anotherBrowser, "/api/session", "POST", Map.of("token", challenge.get("token").getAsString(),
                    "username", username, "password", password)), 201);
            runCompose("up", "-d", "--no-deps", "--force-recreate", "register-service", "authentication-service", "game-service");
            awaitAuthenticationService();
            var restored = awaitProxyRead(anotherBrowser, "/api/session");
            assertTrue(restored.get("authenticated").getAsBoolean());
            assertEquals(playerId, restored.getAsJsonObject("viewer").get("id").getAsString());
            assertEquals(otherAccount.get("token"), restored.get("token"));
            assertEquals(token, awaitProxyRead(white, "/api/session").get("token").getAsString());
            try (var guest = newBrowser()) {
                loadState(guest);
                var untrustedQuery = send(guest, "/api/matches?playerId=" + playerId, "GET", null);
                assertEquals(200, untrustedQuery.statusCode(), untrustedQuery.body());
                assertEquals("[]", untrustedQuery.body());
            }
            var history = send(anotherBrowser, "/api/matches", "GET", null);
            assertEquals(200, history.statusCode(), history.body());
            assertEquals("no-store", history.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(history.headers().allValues("Set-Cookie").isEmpty());
            var entry = JsonParser.parseString(history.body()).getAsJsonArray().get(0).getAsJsonObject();
            assertEquals(code, entry.get("code").getAsString());
            assertEquals("Historical account Alice", entry.getAsJsonObject("white").get("name").getAsString());
            assertFalse(entry.has("token"));
            assertEquals("Account Alice", awaitProxyRead(anotherBrowser, "/api/profile")
                    .getAsJsonObject("profile").get("name").getAsString());
            recordMove(anotherBrowser, code, restored.get("token").getAsString(), "g1", "f3");
            readJsonResponse(sendJson(anotherBrowser, "/api/accounts/current", "DELETE", Map.of(
                    "token", restored.get("token").getAsString(), "password", password)), 200);
            readJsonResponse(send(white, "/api/state", "GET", null), 401);
            readJsonResponse(send(white, "/api/matches", "GET", null), 401);
            var recorded = readJsonResponse(send(white, "/games/" + code, "GET", null), 200).getAsJsonObject("room");
            assertEquals(3, recorded.getAsJsonArray("moves").size());
            assertEquals("Historical account Alice", recorded.getAsJsonObject("white").get("name").getAsString());
            for (String internal : List.of("/accounts", "/sessions", "/players/current"))
                assertEquals(404, send(white, internal, "GET", null).statusCode());
        }
    }

    private void awaitAuthenticationService() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        try (var browser = newBrowser()) {
            while (System.nanoTime() < deadline) {
                try {
                    var challenge = send(browser, "/api/session", "GET", null);
                    if (challenge.statusCode() == 200) {
                        String token = readJsonResponse(challenge, 200).get("token").getAsString();
                        if (sendJson(browser, "/api/session", "POST", Map.of("token", token, "username", "not-registered",
                                "password", "a deliberately invalid password")).statusCode() == 401) return;
                    }
                } catch (java.io.IOException ignored) {}
                Thread.sleep(200);
            }
        }
        fail("The Docker authentication service did not become available. See " + logDirectory);
    }

    private Path findRepositoryRoot() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.isRegularFile(directory.resolve("compose.yaml"))) directory = directory.getParent();
        return java.util.Objects.requireNonNull(directory, "Run the Docker checks from the Maven project.");
    }

    private Path runCompose(String... arguments) throws Exception {
        return runCompose(false, arguments);
    }

    private Path runCompose(boolean withReplicas, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("docker", "compose", "-f",
                repositoryRoot.resolve("compose.yaml").toString(), "-p", projectName));
        if (withReplicas) command.addAll(List.of("-f", repositoryRoot.resolve("compose.replicas.yaml").toString()));
        command.addAll(List.of(arguments));
        return runDocker(command);
    }

    private Path runDocker(List<String> command) throws Exception {
        Path output = logDirectory.resolve("command-" + ++commandNumber + ".log");
        var builder = new ProcessBuilder(command).directory(repositoryRoot.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().put("REGALIA_PORT", Integer.toString(origin.getPort()));
        builder.environment().put("REGALIA_MATCHES_TOKEN", coordinatorToken);
        builder.environment().put("REGALIA_GAME_GATEWAY_TOKEN", gatewayToken);
        builder.environment().put("REGALIA_BROWSER_SESSION_KEY", sessionKey);
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(5, TimeUnit.MINUTES), "Docker command timed out. See " + output);
            assertEquals(0, process.exitValue(), "Docker command failed. See " + output);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        return output;
    }

    private static String generateBrowserSessionKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private void awaitGameService() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        try (var browser = newBrowser()) {
            while (System.nanoTime() < deadline) {
                try {
                    if (send(browser, "/api/state", "GET", null).statusCode() == 200) return;
                } catch (java.io.IOException ignored) {}
                Thread.sleep(200);
            }
        }
        fail("The Docker game service did not become available. See " + logDirectory);
    }

    private JsonObject awaitProxyRead(HttpClient browser, String path) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        HttpResponse<String> response = send(browser, path, "GET", null);
        while (response.statusCode() == 503 && System.nanoTime() < deadline) {
            Thread.sleep(200);
            response = send(browser, path, "GET", null);
        }
        return readJsonResponse(response, 200);
    }

    private HttpResponse<String> awaitCoordinatedCreation(HttpClient browser, Map<String, String> creation) throws Exception {
        return awaitMatchCommand(browser, "/games", creation);
    }

    private JsonObject awaitSavedMatch(HttpClient browser) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        HttpResponse<String> response;
        do {
            response = send(browser, "/api/matches", "GET", null);
            if (response.statusCode() != 503) break;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        assertEquals(200, response.statusCode(), response.body());
        var matches = JsonParser.parseString(response.body()).getAsJsonArray();
        assertEquals(1, matches.size());
        return matches.get(0).getAsJsonObject();
    }

    private HttpResponse<String> awaitMatchCommand(HttpClient browser, String path, Map<String, String> command) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        HttpResponse<String> response;
        do {
            response = sendJson(browser, path, "POST", command);
            if (response.statusCode() != 503) return response;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        return response;
    }

    private HttpClient newBrowser() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private HttpResponse<String> send(HttpClient browser, String path, String method, String body) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(15));
        if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
        else request.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> sendJson(HttpClient browser, String path, String method, Map<String, String> fields) throws Exception {
        return send(browser, path, method, encodeJson(fields));
    }

    private String encodeJson(Map<String, String> fields) {
        JsonObject body = new JsonObject();
        fields.forEach(body::addProperty);
        return body.toString();
    }

    private JsonObject readJsonResponse(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow()
                .toLowerCase(Locale.ROOT).startsWith("application/json"));
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private JsonObject loadState(HttpClient browser) throws Exception {
        return readJsonResponse(send(browser, "/api/state", "GET", null), 200);
    }

    private JsonObject joinRoom(HttpClient browser, String code, String token, String name) throws Exception {
        return readJsonResponse(sendJoin(browser, code, token, name), 200);
    }

    private HttpResponse<String> sendJoin(HttpClient browser, String code, String token, String name) throws Exception {
        return sendJson(browser, "/api/rooms/participants", "POST", Map.of("code", code, "token", token, "name", name));
    }

    private JsonObject recordMove(HttpClient browser, String code, String token, String from, String to) throws Exception {
        return readJsonResponse(sendJson(browser, "/games/" + code, "PUT",
                Map.of("token", token, "from", from, "to", to)), 200);
    }
}
