package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

public interface GameCreator {
    RecordedMatch createOnce(String operationKey, String code, User creator);

    final class CreationConflict extends IllegalArgumentException {
        public CreationConflict() {
            super("The creation key or room code is already in use.");
        }
    }
}
