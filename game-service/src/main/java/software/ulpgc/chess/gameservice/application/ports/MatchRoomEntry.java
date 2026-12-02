package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;

public interface MatchRoomEntry {
    String enter(String code, User player);
}
