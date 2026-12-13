package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.GameWithSeats;

import java.util.Optional;

public interface GameBlackSeatWriter {
    Optional<GameWithSeats> assignBlackByGameId(String gameId, String whiteId, String blackId);

    final class Conflict extends IllegalArgumentException {
        public Conflict() { super("The game already has a different seat assignment."); }
    }
}
