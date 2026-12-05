package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

import java.util.List;

public interface PlayerMatchReader {
    List<RecordedMatch> findByPlayerId(String playerId);
}
