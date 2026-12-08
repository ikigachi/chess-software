package software.ulpgc.chess.matchesservice.application.ports;

import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.application.domain.model.Room;

import java.util.Optional;

public interface GameReader {
    Optional<Room> findByRoomCode(String code);

    default Optional<GameWithSeats> findRecordedGame(RecordedMatch match) {
        return findByRoomCode(match.code()).map(GameWithSeats::from);
    }
}
