package software.ulpgc.chess.gameservice.application.ports;

import software.ulpgc.chess.application.domain.model.GameWithSeats;

import java.util.Optional;

public interface GameById {
    Optional<GameWithSeats> findByGameId(String gameId);
}
