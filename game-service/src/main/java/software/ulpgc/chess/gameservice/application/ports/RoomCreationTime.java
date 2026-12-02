package software.ulpgc.chess.gameservice.application.ports;

import java.time.Instant;

public interface RoomCreationTime {
    Instant createdAt(String code);
}
