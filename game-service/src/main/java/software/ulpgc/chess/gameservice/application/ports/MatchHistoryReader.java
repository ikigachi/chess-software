package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.User;

import java.util.List;

public interface MatchHistoryReader {
    List<RecordedMatch> findByPlayer(User player);
}
