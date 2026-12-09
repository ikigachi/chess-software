package software.ulpgc.chess.application.domain.model;

public record Room(String code, User white, User black, Game game) {

    public Room {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("Room must have a code");
        if (white == null || game == null)
            throw new IllegalArgumentException("Room must have a creator and game");
        if (black != null && white.id().equals(black.id()))
            throw new IllegalArgumentException("Players must be different users");
    }

    public static Room create(String code, User creator) {
        return new Room(code, creator, null, Game.initial(code));
    }

    public Room join(User user) {
        if (user == null)
            throw new IllegalArgumentException("User cannot be null");
        if (black != null)
            throw new IllegalArgumentException("Room is full");
        if (white.id().equals(user.id()))
            throw new IllegalArgumentException("User already belongs to this room");
        return new Room(code, white, user, game);
    }

    public Room move(User user, Move move) {
        Game moved = GameWithSeats.from(this).move(playerId(user), move);
        return new Room(code, white, black, moved);
    }

    public boolean hasPlayer(User user) {
        return user != null && (white.id().equals(user.id())
                || black != null && black.id().equals(user.id()));
    }

    public void validateTurn(User user) {
        GameWithSeats.from(this).validateTurn(playerId(user));
    }

    public boolean ownsPiece(User user, Square square) {
        Color color = GameWithSeats.colorOf(playerId(user), white.id(), blackId());
        Piece piece = game.pieceAt(square);
        return piece != null && piece.color() == color;
    }

    String blackId() {
        return playerId(black);
    }

    private static String playerId(User user) {
        return user == null ? null : user.id();
    }
}
