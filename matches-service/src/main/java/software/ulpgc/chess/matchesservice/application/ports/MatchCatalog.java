package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

public interface MatchCatalog {
    void record(RecordedMatch match);
}
