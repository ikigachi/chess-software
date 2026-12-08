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
        return new GameWithSeats(room.game(), room.white().id(), room.black() == null ? null : room.black().id());
    }
}
