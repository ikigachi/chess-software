package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.PlayerMatchReader;

import java.util.List;
import java.util.Objects;

public final class ListPlayerMatchesUseCase {
    private final PlayerMatchReader matches;

    public ListPlayerMatchesUseCase(PlayerMatchReader matches) {
        this.matches = Objects.requireNonNull(matches);
    }

    public List<RecordedMatch> execute(String playerId) {
        if (playerId == null || playerId.isBlank()) throw new IllegalArgumentException("Enter the player identifier.");
        return matches.findByPlayerId(playerId);
    }
}
