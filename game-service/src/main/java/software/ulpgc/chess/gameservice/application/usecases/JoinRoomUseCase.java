package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.BlackSeatWriter;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;

import java.util.Objects;

public class JoinRoomUseCase {
    private final RoomRepository repository;
    private final BlackSeatWriter seats;

    public JoinRoomUseCase(RoomRepository repository, BlackSeatWriter seats) {
        this.repository = Objects.requireNonNull(repository);
        this.seats = Objects.requireNonNull(seats);
    }

    public Room execute(String code, User user) {
        Room room = repository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("Room not found: " + code));
        Room joined = room.join(user);
        if (!seats.assignBlackSeat(joined)) throw new IllegalArgumentException("Room is full");
        return joined;
    }
}
