package software.ulpgc.chess.application.domain.model;

public record GameWithSeats(Game game, String whiteId, String blackId) {
    public GameWithSeats {
        if (game == null) throw new IllegalArgumentException("The assigned seats need a game.");
        if (whiteId == null || whiteId.isBlank())
            throw new IllegalArgumentException("The game needs an assigned White player.");
        if (blackId != null && (blackId.isBlank() || blackId.equals(whiteId)))
            throw new IllegalArgumentException("The Black player must have a different identifier.");
        if (blackId == null && !game.moves().isEmpty())
            throw new IllegalArgumentException("The game has moves without an assigned Black player.");
    }

    public static GameWithSeats from(Room room) {
        return new GameWithSeats(room.game(), room.white().id(), room.blackId());
    }

    public Game move(String playerId, Move move) {
        validateTurn(playerId);
        return game.move(move);
    }

    void validateTurn(String playerId) {
        if (blackId == null)
            throw new IllegalArgumentException("Room must have two players before moving");
        if (colorOf(playerId, whiteId, blackId) != game.turn())
            throw new IllegalArgumentException("It is not this user's turn");
    }

    static Color colorOf(String playerId, String whiteId, String blackId) {
        if (playerId == null)
            throw new IllegalArgumentException("User cannot be null");
        if (whiteId.equals(playerId)) return Color.White;
        if (playerId.equals(blackId)) return Color.Black;
        throw new IllegalArgumentException("User does not belong to this room");
    }
}
