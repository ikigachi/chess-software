package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.ports.GameReader;
import software.ulpgc.chess.matchesservice.application.ports.MatchCatalogReader;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

public final class GetMatchUseCase {
    private final GameReader games;
    private final MatchCatalogReader catalog;

    public GetMatchUseCase(GameReader games, MatchCatalogReader catalog) {
        this.games = Objects.requireNonNull(games);
        this.catalog = Objects.requireNonNull(catalog);
    }

    public Optional<MatchDetails> findByCode(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Enter the room code.");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.length() > 30) throw new IllegalArgumentException("The room code is too long.");
        var savedMatch = catalog.findByCode(normalized);
        var room = games.findByRoomCode(normalized);
        if (savedMatch.isEmpty()) return room.map(value -> new MatchDetails(value, Optional.empty()));
        Room gameRoom = room.orElseThrow(() -> new IllegalStateException("The catalog game is unavailable."));
        return Optional.of(combineWithCatalog(gameRoom, savedMatch.orElseThrow()));
    }

    private MatchDetails combineWithCatalog(Room gameRoom, RecordedMatch match) {
        if (!gameRoom.game().id().equals(match.gameId()))
            throw new IllegalStateException("The game does not match the catalog entry.");
        if (!gameRoom.white().id().equals(match.white().id())
                || !Objects.equals(playerId(gameRoom.black()), playerId(match.black())))
            throw new IllegalStateException("The seats do not match the catalog entry.");
        var room = new Room(match.code(), match.white(), match.black(), gameRoom.game());
        return new MatchDetails(room, Optional.of(match.createdAt()));
    }

    private String playerId(User player) {
        return player == null ? null : player.id();
    }

    public record MatchDetails(Room room, Optional<Instant> createdAt) {}
}
