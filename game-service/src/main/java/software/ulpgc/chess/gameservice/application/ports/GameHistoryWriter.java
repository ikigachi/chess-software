package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;

public interface GameHistoryWriter {
    boolean saveGameIfCurrent(GameWithSeats expected, Game updated);
}
