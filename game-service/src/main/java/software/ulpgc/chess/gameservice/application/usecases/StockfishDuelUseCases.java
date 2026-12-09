package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;
import software.ulpgc.chess.gameservice.application.ports.ChessEngine;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;

import java.util.Objects;
import java.util.concurrent.Semaphore;

public final class StockfishDuelUseCases {
    private static final User STOCKFISH = new User("stockfish", "Stockfish");
    private final RoomRepository rooms;
    private final GameHistoryWriter history;
    private final ChessEngine engine;
    private final Semaphore search = new Semaphore(1);

    public StockfishDuelUseCases(RoomRepository rooms, GameHistoryWriter history, ChessEngine engine) {
        this.rooms = Objects.requireNonNull(rooms);
        this.history = Objects.requireNonNull(history);
        this.engine = Objects.requireNonNull(engine);
    }

    public static boolean isStockfishDuel(Room room) {
        return room.black() != null && STOCKFISH.id().equals(room.black().id());
    }

    public Room createOrResume(String code, User player) {
        var stored = rooms.findByCode(code);
        if (stored.isPresent()) {
            Room room = stored.get();
            if (!isStockfishDuel(room) || !room.white().id().equals(player.id()))
                throw new RoomCreationConflictException("Room already exists: " + code);
            return room;
        }
        Room room = Room.create(code, player).join(STOCKFISH);
        rooms.save(room);
        return room;
    }

    public Game prepareTurn(GameWithSeats expected, String playerId, Move move) {
        if (!STOCKFISH.id().equals(expected.blackId()) || !expected.whiteId().equals(playerId))
            throw new IllegalArgumentException("Only White can play this duel.");
        Game afterPlayerMove = expected.move(playerId, move);
        var state = afterPlayerMove.state();
        if (state.isCheckmate() || state.isStalemate()) return afterPlayerMove;
        if (!search.tryAcquire()) throw new IllegalStateException("Stockfish is busy.");
        try {
            Move reply = engine.suggestMove(afterPlayerMove)
                    .orElseThrow(() -> new IllegalStateException("Stockfish did not return a move."));
            return new GameWithSeats(afterPlayerMove, expected.whiteId(), expected.blackId()).move(STOCKFISH.id(), reply);
        } finally {
            search.release();
        }
    }

    public boolean saveTurnIfCurrent(GameWithSeats expected, Game updated) {
        return history.saveGameIfCurrent(expected, updated);
    }
}
