package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;

import java.util.Optional;

public interface MatchCatalogReader {
    Optional<RecordedMatch> findByCode(String code);
}
