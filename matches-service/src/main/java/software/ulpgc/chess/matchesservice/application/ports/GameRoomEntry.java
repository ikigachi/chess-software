package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;

public interface GameRoomEntry {
    Room enter(String code, User player);
}
