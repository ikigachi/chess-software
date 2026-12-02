package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.User;

public interface MatchCreator {
    String createOnce(String operationKey, String code, User creator);
}
