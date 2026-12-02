package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.matchesservice.application.ports.GameRoomEntry;

import java.util.Locale;
import java.util.Objects;

public final class EnterMatchUseCase {
    private final GameRoomEntry games;

    public EnterMatchUseCase(GameRoomEntry games) {
        this.games = Objects.requireNonNull(games);
    }

    public Room execute(String code, User player) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Enter the room code.");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.length() > 30) throw new IllegalArgumentException("The room code is too long.");
        if (player == null) throw new IllegalArgumentException("Enter the player.");
        Room room = games.enter(normalized, player);
        if (room == null || !normalized.equals(room.code()) || !room.hasPlayer(player))
            throw new IllegalStateException("The game response does not confirm room entry.");
        return room;
    }
}
