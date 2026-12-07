package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;

import java.util.Objects;

public class MoveUseCase {
    private final RoomRepository repository;

    public MoveUseCase(RoomRepository repository) {
        this.repository = Objects.requireNonNull(repository);
    }

    public Room execute(String code, User user, Move move) {
        Room room = repository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("Room not found: " + code));
        return execute(room, user, move);
    }

    public Room execute(Room room, User user, Move move) {
        Room moved = room.move(user, move);
        repository.save(moved);
        return moved;
    }
}
