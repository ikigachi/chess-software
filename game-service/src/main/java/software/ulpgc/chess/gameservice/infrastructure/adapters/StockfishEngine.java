package software.ulpgc.chess.gameservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Piece;
import software.ulpgc.chess.application.domain.model.Promotion;
import software.ulpgc.chess.application.domain.model.Square;
import software.ulpgc.chess.application.domain.model.State;
import software.ulpgc.chess.gameservice.application.ports.ChessEngine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

public final class StockfishEngine implements ChessEngine {
    private static final long SEARCH_MILLIS = 500;
    private static final Map<Promotion, Character> PROMOTION_SUFFIX =
            Map.of(Promotion.Queen, 'q', Promotion.Rook, 'r', Promotion.Bishop, 'b', Promotion.Knight, 'n');
    private final List<String> command;
    private final long responseTimeoutMillis;

    public StockfishEngine(Path executable) {
        this(List.of(Objects.requireNonNull(executable).toString()), Duration.ofSeconds(10));
    }

    StockfishEngine(List<String> command, Duration responseTimeout) {
        this.command = List.copyOf(command);
        responseTimeoutMillis = responseTimeout.toMillis();
        if (responseTimeoutMillis <= 0) throw new IllegalArgumentException("The engine timeout must be positive.");
    }

    @Override public Optional<Move> suggestMove(Game game) {
        Objects.requireNonNull(game);
        if (game.state().isCheckmate() || game.state().isStalemate()) return Optional.empty();

        Process engine = startEngine();
        var response = new FutureTask<>(() -> requestMove(engine, game));
        try {
            Thread.startVirtualThread(response);
            return Optional.of(response.get(responseTimeoutMillis, TimeUnit.MILLISECONDS));
        } catch (TimeoutException exception) {
            throw new IllegalStateException("Stockfish did not respond in time.", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Stockfish could not suggest a move.", exception.getCause());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The Stockfish request was interrupted.", exception);
        } finally {
            engine.destroyForcibly();
            response.cancel(true);
        }
    }

    private Process startEngine() {
        try {
            return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start Stockfish.", exception);
        }
    }

    private Move requestMove(Process engine, Game game) throws IOException {
        try (var input = engine.outputWriter(StandardCharsets.UTF_8);
             var output = engine.inputReader(StandardCharsets.UTF_8)) {
            sendCommand(input, "uci");
            readUntil(output, "uciok"::equals);
            sendCommand(input, "isready");
            readUntil(output, "readyok"::equals);
            sendCommand(input, positionCommand(game));
            sendCommand(input, "go movetime " + SEARCH_MILLIS);
            String result = readUntil(output, line -> line.equals("bestmove") || line.startsWith("bestmove "));
            Move move = readBestMove(result);
            game.state().move(move);
            return move;
        }
    }

    private void sendCommand(BufferedWriter input, String value) throws IOException {
        input.write(value);
        input.newLine();
        input.flush();
    }

    private String readUntil(BufferedReader output, Predicate<String> expected) throws IOException {
        String line;
        while ((line = output.readLine()) != null) {
            if (expected.test(line)) return line;
        }
        throw new IOException("Stockfish closed its output before completing the request.");
    }

    private String positionCommand(Game game) {
        if (game.moves().isEmpty()) return "position startpos";
        var history = new StringJoiner(" ", "position startpos moves ", "");
        var position = State.initial();
        for (Move move : game.moves()) {
            var next = position.move(move);
            Promotion promotion = move.promotion();
            Piece piece = position.pieceAt(move.from());
            if (promotion == null && (piece == Piece.WhitePawn || piece == Piece.BlackPawn)
                    && next.pieceAt(move.to()) != piece) promotion = Promotion.Queen;
            String suffix = promotion == null ? "" : PROMOTION_SUFFIX.get(promotion).toString();
            history.add(move.from().coordinate() + move.to().coordinate() + suffix);
            position = next;
        }
        return history.toString();
    }

    private Move readBestMove(String response) throws IOException {
        String[] fields = response.split("\\s+");
        if (fields.length < 2 || !fields[1].matches("[a-h][1-8][a-h][1-8][a-z]?"))
            throw new IOException("Stockfish returned an invalid best move.");
        String move = fields[1];
        Promotion promotion = move.length() == 5 ? readPromotion(move.charAt(4)) : null;
        return new Move(Square.at(move.substring(0, 2)), Square.at(move.substring(2, 4)), promotion);
    }

    private Promotion readPromotion(char suffix) throws IOException {
        for (var promotion : PROMOTION_SUFFIX.entrySet()) {
            if (promotion.getValue() == suffix) return promotion.getKey();
        }
        throw new IOException("Stockfish returned an invalid promotion.");
    }
}
