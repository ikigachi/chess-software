package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;

final class GameServiceHttp implements AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private final URI origin;
    private final HttpClient client;

    GameServiceHttp(URI origin) {
        if (origin == null || origin.getHost() == null || origin.getScheme() == null
                || !Set.of("http", "https").contains(origin.getScheme())
                || origin.getRawUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !Set.of("", "/").contains(origin.getPath()))
            throw new IllegalArgumentException("Game service must be an HTTP origin.");
        this.origin = origin;
        client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2)).build();
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(4));
    }

    HttpResponse<byte[]> send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.limiting(
                HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
    }

    @Override public void close() { client.close(); }
}
