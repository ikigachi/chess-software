package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.User;

public interface GameSeatAssigner {
    void assignBlack(RecordedMatch match, User player);
}
