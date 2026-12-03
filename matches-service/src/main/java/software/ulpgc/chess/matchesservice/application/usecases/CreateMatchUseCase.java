package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.GameCreator;
import software.ulpgc.chess.matchesservice.application.ports.MatchCreationStore;

import java.util.Objects;

public final class CreateMatchUseCase {
    private final MatchCreationStore creations;
    private final GameCreator games;

    public CreateMatchUseCase(MatchCreationStore creations, GameCreator games) {
        this.creations = Objects.requireNonNull(creations);
        this.games = Objects.requireNonNull(games);
    }

    public MatchCreation execute(String operationKey, String code, User creator) {
        MatchCreation reservation = creations.reserve(operationKey, code, creator);
        if (reservation.isConfirmed()) return reservation;

        RecordedMatch match;
        try {
            match = games.createOnce(reservation.operationKey(), reservation.code(), reservation.creator());
        } catch (GameCreator.CreationConflict conflict) {
            creations.reject(reservation.operationKey());
            throw MatchCreationStore.CreationConflict.rejectedCreation();
        }
        if (match == null || !reservation.code().equals(match.code()) || !reservation.creator().equals(match.white()))
            throw new IllegalStateException("The game response does not match the reservation.");
        return creations.confirm(reservation.operationKey(), match);
    }
}
