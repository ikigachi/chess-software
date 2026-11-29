package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;

public interface GameCreator {
    Room createOnce(String operationKey, String code, User creator);

    final class CreationConflict extends IllegalArgumentException {
        public CreationConflict() {
            super("The creation key or room code is already in use.");
        }
    }
}
