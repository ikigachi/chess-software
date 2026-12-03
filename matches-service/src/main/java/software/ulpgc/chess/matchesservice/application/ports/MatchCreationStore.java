package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;
import software.ulpgc.chess.matchesservice.application.domain.model.RecordedMatch;

public interface MatchCreationStore {
    MatchCreation reserve(String operationKey, String code, User creator);
    MatchCreation confirm(String operationKey, RecordedMatch match);
    void reject(String operationKey);

    final class CreationConflict extends IllegalArgumentException {
        public CreationConflict(String message) { super(message); }

        public static CreationConflict rejectedCreation() {
            return new CreationConflict("Game service rejected this creation. Use a new operation key.");
        }
    }
}
