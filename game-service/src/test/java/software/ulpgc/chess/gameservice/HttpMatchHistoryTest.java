package software.ulpgc.chess.gameservice;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.infrastructure.adapters.clients.HttpMatchesService;

import java.net.URI;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HttpMatchHistoryTest {
    @Test void theHttpClientRejectsHistoryBelongingToADifferentPlayer() {
        String gateway = "test-game-gateway-key-0123456789abc";
        String entry = """
                [{"code":"ROOM01","gameId":"game01","createdAt":"2025-03-04T05:06:07Z",
                  "white":{"id":"alice","name":"Recorded Alice"},"black":null}]
                """;
        var body = new AtomicReference<>(entry);
        var source = Javalin.create(config -> config.routes.get("/internal/players/alice/matches", context -> {
            assertEquals("Bearer " + gateway, context.header("Authorization"));
            assertNull(context.header("Cookie"));
            context.contentType("application/json").result(body.get());
        })).start("127.0.0.1", 0);
        try (var matches = new HttpMatchesService(URI.create("http://127.0.0.1:" + source.port()), gateway)) {
            var alice = new User("alice", "Updated profile");
            var saved = matches.findByPlayer(alice).getFirst();
            assertEquals("Recorded Alice", saved.white().name());
            assertEquals(Instant.parse("2025-03-04T05:06:07Z"), saved.createdAt());
            body.set(entry.replace("\"alice\"", "\"bob\""));
            assertThrows(IllegalStateException.class, () -> matches.findByPlayer(alice));
            body.set(entry.replace("2025-03-04T05:06:07Z", "invalid-date"));
            assertThrows(IllegalStateException.class, () -> matches.findByPlayer(alice));
        } finally {
            source.stop();
        }
    }
}
