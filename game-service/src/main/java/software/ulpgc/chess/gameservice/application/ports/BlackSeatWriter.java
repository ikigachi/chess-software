package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.Room;

public interface BlackSeatWriter {
    boolean assignBlackSeat(Room joinedRoom);
}
