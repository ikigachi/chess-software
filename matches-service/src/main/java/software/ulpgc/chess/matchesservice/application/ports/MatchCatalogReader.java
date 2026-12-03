package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

import java.util.Optional;

public interface MatchCatalogReader {
    Optional<RecordedMatch> findByCode(String code);
}
