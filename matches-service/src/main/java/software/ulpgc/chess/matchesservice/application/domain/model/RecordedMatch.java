package software.ulpgc.chess.matchesservice.application.domain.model;

import software.ulpgc.chess.application.domain.model.User;

import java.time.Instant;

public record RecordedMatch(String code, String gameId, User white, User black, Instant createdAt) {
    public RecordedMatch {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("The match needs a room code.");
        if (gameId == null || gameId.isBlank()) throw new IllegalArgumentException("The match needs a game identifier.");
        if (white == null || createdAt == null) throw new IllegalArgumentException("The match needs a creator and creation time.");
        if (black != null && white.id().equals(black.id())) throw new IllegalArgumentException("Players must be different users.");
    }

    public boolean hasPlayer(User player) {
        return player != null && (white.id().equals(player.id()) || black != null && black.id().equals(player.id()));
    }
}
