package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Move;

import java.util.Optional;

public interface ChessEngine {
    Optional<Move> suggestMove(Game game);
}
