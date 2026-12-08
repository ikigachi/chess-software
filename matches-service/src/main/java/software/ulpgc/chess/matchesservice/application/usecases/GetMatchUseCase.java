package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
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
        if (savedMatch.isEmpty())
            return games.findByRoomCode(normalized).map(room -> new MatchDetails(room, Optional.empty()));
        RecordedMatch match = savedMatch.orElseThrow();
        var game = games.findRecordedGame(match)
                .orElseThrow(() -> new IllegalStateException("The catalog game is unavailable."));
        return Optional.of(combineWithCatalog(game, match));
    }

    private MatchDetails combineWithCatalog(GameWithSeats game, RecordedMatch match) {
        if (!game.game().id().equals(match.gameId()))
            throw new IllegalStateException("The game does not match the catalog entry.");
        String catalogBlackId = match.black() == null ? null : match.black().id();
        if (!match.white().id().equals(game.whiteId()) || !Objects.equals(catalogBlackId, game.blackId()))
            throw new IllegalStateException("The seats do not match the catalog entry.");
        var room = new Room(match.code(), match.white(), match.black(), game.game());
        return new MatchDetails(room, Optional.of(match.createdAt()));
    }

    public record MatchDetails(Room room, Optional<Instant> createdAt) {}
}
