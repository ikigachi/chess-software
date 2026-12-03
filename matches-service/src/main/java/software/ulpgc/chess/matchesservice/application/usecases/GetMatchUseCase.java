package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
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
        if (savedMatch.isPresent() && (room.isEmpty() || !room.orElseThrow().game().id().equals(savedMatch.orElseThrow().gameId())))
            throw new IllegalStateException("The game does not match the catalog entry.");
        return room.map(value -> new MatchDetails(value, savedMatch.map(RecordedMatch::createdAt)));
    }

    public record MatchDetails(Room room, Optional<Instant> createdAt) {}
}
