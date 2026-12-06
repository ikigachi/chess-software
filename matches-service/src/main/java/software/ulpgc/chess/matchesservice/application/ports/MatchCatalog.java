package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;

public interface MatchCatalog {
    void record(RecordedMatch match);
}
