package software.ulpgc.chess.matchesservice.application.domain.model;

import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.User;

import java.util.UUID;

public record MatchCreation(String operationKey, String code, User creator, UUID requestedGameId, String gameId) {
    public MatchCreation {
        if (operationKey == null || operationKey.isBlank() || operationKey.length() > 128)
            throw new IllegalArgumentException("Enter an operation key between 1 and 128 characters.");
        if (code == null || !code.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Enter a canonical room code.");
        if (creator == null) throw new IllegalArgumentException("Enter the match creator.");
        if (gameId != null && gameId.isBlank()) throw new IllegalArgumentException("Enter a game identifier.");
        if (gameId != null && requestedGameId != null && !requestedGameId.toString().equals(gameId))
            throw new IllegalArgumentException("The confirmed game identifier must match the requested one.");
    }

    public static MatchCreation pending(String operationKey, String code, User creator) {
        return new MatchCreation(operationKey, code, creator, UUID.randomUUID(), null);
    }

    public boolean isConfirmed() { return gameId != null; }

    public boolean hasSameRequest(MatchCreation other) {
        return operationKey.equals(other.operationKey) && code.equals(other.code) && creator.equals(other.creator);
    }

    public boolean matchesGame(RecordedMatch match) {
        return match != null && code.equals(match.code()) && creator.equals(match.white())
                && (requestedGameId == null || requestedGameId.toString().equals(match.gameId()));
    }
}
