package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.User;

import java.util.Optional;

public interface MatchCatalog {
    Optional<EntryReservation> reserveEntry(String code, User player);
    void releaseEntry(String code, User player);
    void record(RecordedMatch match);

    record EntryReservation(RecordedMatch match, User player, boolean usesGameUuid) {
        public String gameId() { return match.gameId(); }
    }
}
