package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;

import java.util.Objects;

public final class EnterRoomUseCase {
    private final GetRoomUseCase get;
    private final JoinRoomUseCase join;

    public EnterRoomUseCase(GetRoomUseCase get, JoinRoomUseCase join) {
        this.get = Objects.requireNonNull(get);
        this.join = Objects.requireNonNull(join);
    }

    public Room execute(String code, User user) {
        return execute(code, user, null);
    }

    public Room execute(String code, User user, String expectedGameId) {
        Room room = get.execute(code);
        if (expectedGameId != null && !expectedGameId.equals(room.game().id()))
            throw new IllegalStateException("The room belongs to a different game.");
        if (room.hasPlayer(user)) return room;
        try {
            return join.execute(code, user);
        } catch (IllegalArgumentException rejection) {
            Room current = get.execute(code);
            if (current.game().id().equals(room.game().id()) && current.hasPlayer(user)) return current;
            throw rejection;
        }
    }
}
