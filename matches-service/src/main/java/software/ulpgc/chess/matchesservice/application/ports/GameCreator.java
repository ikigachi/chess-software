package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;

public interface GameCreator {
    RecordedMatch createOnce(MatchCreation reservation);

    final class CreationConflict extends IllegalArgumentException {
        public CreationConflict() {
            super("The creation key or room code is already in use.");
        }
    }
}
