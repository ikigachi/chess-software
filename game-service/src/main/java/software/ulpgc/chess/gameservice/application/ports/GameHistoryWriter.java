package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Room;

public interface GameHistoryWriter {
    boolean saveGameIfCurrent(Room expected, Game updated);
}
