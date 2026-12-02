package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

public interface GameRoomEntry {
    RecordedMatch enter(String code, User player);
}
