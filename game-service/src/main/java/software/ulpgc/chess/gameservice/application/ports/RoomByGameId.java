package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.Room;

import java.util.Optional;

public interface RoomByGameId {
    Optional<Room> findByGameId(String gameId);
}
