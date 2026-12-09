package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.gameservice.application.domain.model.GameCreation;

public interface GameCreationStore {
    GameWithSeats createOnce(GameCreation creation);

    final class Conflict extends IllegalArgumentException {
        public Conflict(String message) {
            super(message);
        }
    }
}
