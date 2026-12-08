package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.JsonParseException;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.matchesservice.application.ports.GameReader;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

public final class HttpGameReader implements GameReader, AutoCloseable {
    private final GameServiceHttp http;
    private final GameJsonCodec codec = new GameJsonCodec();
    private final String authorization;

    public HttpGameReader(URI origin) {
        this(origin, null);
    }

    public HttpGameReader(URI origin, String coordinatorToken) {
        if (coordinatorToken != null && !coordinatorToken.matches("[A-Za-z0-9_-]{32,128}"))
            throw new IllegalArgumentException("The coordinator token must contain 32-128 URL-safe characters.");
        http = new GameServiceHttp(origin);
        authorization = coordinatorToken == null ? null : "Bearer " + coordinatorToken;
    }

    @Override public Optional<Room> findByRoomCode(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Room code cannot be empty.");
        String path = "/games/" + URLEncoder.encode(code, StandardCharsets.UTF_8).replace("+", "%20");
        return read(http.request(path).GET().build(), body -> {
            Room room = codec.readRoom(body);
            if (!code.equals(room.code())) throw new IOException("Game service returned a different room.");
            return room;
        });
    }

    @Override public Optional<GameWithSeats> findRecordedGame(RecordedMatch match) {
        String gameId = match.gameId();
        if (authorization == null || !gameId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            return GameReader.super.findRecordedGame(match);
        var request = http.request("/internal/games/" + gameId).header("Authorization", authorization).GET().build();
        return read(request, codec::readInternalGame);
    }

    private <T> Optional<T> read(HttpRequest request, GameResponseReader<T> decode) {
        try {
            var response = http.send(request);
            if (response.statusCode() == 404) return Optional.empty();
            if (response.statusCode() != 200) throw new IOException("Game service rejected the query.");
            return Optional.of(decode.read(response.body()));
        } catch (IOException | JsonParseException | IllegalArgumentException exception) {
            throw new IllegalStateException("Game service is unavailable.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Game query was interrupted.", exception);
        }
    }

    @FunctionalInterface
    private interface GameResponseReader<T> {
        T read(byte[] body) throws IOException;
    }

    @Override public void close() { http.close(); }
}
