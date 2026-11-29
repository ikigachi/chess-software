package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.JsonParseException;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.matchesservice.application.ports.GameReader;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

public final class HttpGameReader implements GameReader, AutoCloseable {
    private final GameServiceHttp http;
    private final GameJsonCodec codec = new GameJsonCodec();

    public HttpGameReader(URI origin) {
        http = new GameServiceHttp(origin);
    }

    @Override public Optional<Room> findByRoomCode(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Room code cannot be empty.");
        String path = "/games/" + URLEncoder.encode(code, StandardCharsets.UTF_8).replace("+", "%20");
        try {
            var response = http.send(http.request(path).GET().build());
            if (response.statusCode() == 404) return Optional.empty();
            if (response.statusCode() != 200) throw new IOException("Game service rejected the query.");
            Room room = codec.readRoom(response.body());
            if (!code.equals(room.code())) throw new IOException("Game service returned a different room.");
            return Optional.of(room);
        } catch (IOException | JsonParseException | IllegalArgumentException exception) {
            throw new IllegalStateException("Game service is unavailable.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Game query was interrupted.", exception);
        }
    }

    @Override public void close() { http.close(); }
}
