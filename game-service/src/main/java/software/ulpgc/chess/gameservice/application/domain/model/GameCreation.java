package software.ulpgc.chess.gameservice.application.domain.model;

public record GameCreation(String operationKey, String gameId, String whiteId, String roomCode) {
    public GameCreation(String operationKey, String gameId, String whiteId) {
        this(operationKey, gameId, whiteId, null);
    }

    public GameCreation {
        RoomCreation.requireOperationKey(operationKey);
        if (gameId == null || gameId.isBlank())
            throw new IllegalArgumentException("Game must have an identifier");
        if (whiteId == null || whiteId.isBlank())
            throw new IllegalArgumentException("The game needs an assigned White player.");
        if (roomCode != null && !roomCode.matches("[A-Z0-9_-]{1,30}"))
            throw new IllegalArgumentException("Use a canonical room code of 1-30 uppercase letters, digits, hyphens or underscores.");
    }
}
