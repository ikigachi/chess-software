package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;

import java.util.Objects;

public class MoveUseCase {
    private final GameHistoryWriter history;

    public MoveUseCase(GameHistoryWriter history) {
        this.history = Objects.requireNonNull(history);
    }

    public Game execute(GameWithSeats expected, String playerId, Move move) {
        Game moved = expected.move(playerId, move);
        if (!history.saveGameIfCurrent(expected, moved)) throw new PositionChanged();
        return moved;
    }

    public static final class PositionChanged extends IllegalStateException {
        public PositionChanged() {
            super("The game has changed. Reload the board before moving.");
        }
    }
}
