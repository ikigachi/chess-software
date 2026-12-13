package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.application.domain.model.RecordedMatch;

public interface GameRoomEntry {
    RecordedMatch enter(String code, String expectedGameId, User player);

    final class EntryRejected extends IllegalArgumentException {
        public EntryRejected(String message) { super(message); }
    }
}
