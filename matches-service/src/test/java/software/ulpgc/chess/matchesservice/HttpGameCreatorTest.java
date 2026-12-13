package software.ulpgc.chess.matchesservice;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.infrastructure.http.RoomJsonCodec;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.matchesservice.infrastructure.adapters.HttpGameCommands;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HttpGameCreatorTest {
    private static final String COORDINATOR_TOKEN = "test-matches-creation-key-0123456789";
    private final User creator = new User("alice", "Recorded Alice");

    @Test void aSuccessStatusWithAFalseOrMalformedConfirmationDoesNotCompleteCreation() {
        var reservation = MatchCreation.pending("creation-1", "ABC123", creator);
        var body = new AtomicReference<String>();
        var source = Javalin.create(config -> config.routes.put("/internal/games/" + reservation.requestedGameId(),
                context -> context.status(201).contentType("application/json").result(body.get()))).start("127.0.0.1", 0);
        try (var games = new HttpGameCommands(originOf(source), COORDINATOR_TOKEN)) {
            var codec = new RoomJsonCodec();
            for (String response : List.of("{", codec.game(Room.create("ABC123", creator)),
                    codec.createdRoom(Room.create("ABC123", creator), Instant.EPOCH),
                    codec.createdRoom(Room.create("OTHER", creator), Instant.EPOCH),
                    codec.createdRoom(Room.create("ABC123", new User("bob", creator.name())), Instant.EPOCH),
                    codec.createdRoom(Room.create("ABC123", new User(creator.id(), "Renamed Alice")), Instant.EPOCH))) {
                body.set(response);
                assertThrows(IllegalStateException.class, () -> games.createOnce(reservation));
            }
        } finally { source.stop(); }
    }

    @Test void aFailedRequestIsNotRepeatedAndRedirectsAreNotFollowed() {
        var reservation = MatchCreation.pending("creation-1", "ABC123", creator);
        var requests = new AtomicInteger();
        var redirects = new AtomicInteger();
        var status = new AtomicInteger(503);
        var source = Javalin.create(config -> {
            config.routes.put("/internal/games/" + reservation.requestedGameId(), context -> {
                requests.incrementAndGet();
                context.status(status.get()).header("Location", "/unexpected");
            });
            config.routes.put("/unexpected", context -> redirects.incrementAndGet());
        }).start("127.0.0.1", 0);
        try (var games = new HttpGameCommands(originOf(source), COORDINATOR_TOKEN)) {
            assertThrows(IllegalStateException.class, () -> games.createOnce(reservation));
            assertEquals(1, requests.get());
            status.set(307);
            assertThrows(IllegalStateException.class, () -> games.createOnce(reservation));
            assertEquals(2, requests.get());
            assertEquals(0, redirects.get());
        } finally { source.stop(); }
    }

    private URI originOf(Javalin source) {
        return URI.create("http://127.0.0.1:" + source.port());
    }
}
