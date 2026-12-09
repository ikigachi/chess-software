package software.ulpgc.chess.gameservice.application.domain.model;

public record GameCreation(String operationKey, String gameId, String whiteId) {
    public GameCreation {
        RoomCreation.requireOperationKey(operationKey);
        if (gameId == null || gameId.isBlank())
            throw new IllegalArgumentException("Game must have an identifier");
        if (whiteId == null || whiteId.isBlank())
            throw new IllegalArgumentException("The game needs an assigned White player.");
    }
}
