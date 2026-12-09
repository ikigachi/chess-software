package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;

import java.util.Objects;

public class MoveUseCase {
    private final RoomRepository repository;
    private final GameHistoryWriter history;

    public MoveUseCase(RoomRepository repository, GameHistoryWriter history) {
        this.repository = Objects.requireNonNull(repository);
        this.history = Objects.requireNonNull(history);
    }

    public Room execute(String code, User user, Move move) {
        Room room = repository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("Room not found: " + code));
        return execute(room, user, move);
    }

    public Room execute(Room room, User user, Move move) {
        Room moved = room.move(user, move);
        if (!history.saveGameIfCurrent(GameWithSeats.from(room), moved.game())) throw new PositionChanged();
        return moved;
    }

    public static final class PositionChanged extends IllegalStateException {
        public PositionChanged() {
            super("The game has changed. Reload the board before moving.");
        }
    }
}
