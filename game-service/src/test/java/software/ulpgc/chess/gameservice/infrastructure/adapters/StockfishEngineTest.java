package software.ulpgc.chess.gameservice.infrastructure.adapters;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Promotion;
import software.ulpgc.chess.application.domain.model.Square;
import software.ulpgc.chess.gameservice.application.ports.ChessEngine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class StockfishEngineTest {
    @Test void sendsTheSavedPositionAndReadsTheBestMove() throws Exception {
        Game game = playedGame("e2e4 e7e5");
        ChessEngine engine = fakeEngine("position startpos moves e2e4 e7e5", "g1f3", Duration.ofSeconds(5));

        assertEquals(new Move(Square.at("g1"), Square.at("f3")), engine.suggestMove(game).orElseThrow());
        assertEquals(2, game.moves().size());
    }

    @Test void encodesDefaultQueenPromotionsAndDecodesTheEnginesPromotionChoice() throws Exception {
        String moves = "a2a4 h7h5 a4a5 h5h4 a5a6 h4h3 a6b7 h3g2 b7a8";
        Game game = playedGame(moves);
        ChessEngine engine = fakeEngine("position startpos moves " + moves + "q", "g2h1n", Duration.ofSeconds(5));

        assertEquals(new Move(Square.at("g2"), Square.at("h1"), Promotion.Knight), engine.suggestMove(game).orElseThrow());
    }

    @Test void rejectsMalformedAndIllegalMoves() throws Exception {
        Game game = Game.initial("game");
        var malformed = fakeEngine("position startpos", "invalid", Duration.ofSeconds(5));
        var illegal = fakeEngine("position startpos", "e2e5", Duration.ofSeconds(5));

        assertInstanceOf(IOException.class, assertThrows(IllegalStateException.class, () -> malformed.suggestMove(game)).getCause());
        assertInstanceOf(IllegalArgumentException.class, assertThrows(IllegalStateException.class, () -> illegal.suggestMove(game)).getCause());
    }

    @Test void reportsWhenTheEngineDoesNotAnswer() throws Exception {
        ChessEngine engine = fakeEngine("position startpos", "wait", Duration.ofMillis(800));

        var failure = assertTimeout(Duration.ofSeconds(4),
                () -> assertThrows(IllegalStateException.class, () -> engine.suggestMove(Game.initial("game"))));
        assertInstanceOf(TimeoutException.class, failure.getCause());
    }

    @Test void aFinishedGameDoesNotStartTheEngine() {
        ChessEngine engine = new StockfishEngine(Path.of("unavailable-stockfish"));
        assertTrue(engine.suggestMove(playedGame("f2f3 e7e5 g2g4 d8h4")).isEmpty());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REGALIA_STOCKFISH_PATH", matches = ".+")
    void obtainsALegalMoveFromStockfish() {
        ChessEngine engine = new StockfishEngine(Path.of(System.getenv("REGALIA_STOCKFISH_PATH")));
        Game game = playedGame("e2e4 e7e5");
        Move move = engine.suggestMove(game).orElseThrow();
        assertEquals(3, game.move(move).moves().size());
    }

    private Game playedGame(String coordinates) {
        var moves = Arrays.stream(coordinates.split(" "))
                .map(move -> new Move(Square.at(move.substring(0, 2)), Square.at(move.substring(2))))
                .toList();
        return Game.replay("game", moves);
    }

    private ChessEngine fakeEngine(String position, String reply, Duration timeout) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(FakeEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        return new StockfishEngine(List.of(java, "-cp", classes, FakeEngine.class.getName(), position, reply), timeout);
    }

    public static final class FakeEngine {
        public static void main(String[] args) throws IOException {
            try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                expect(input, "uci");
                System.out.println("id name Test engine");
                System.out.println("uciok");
                expect(input, "isready");
                System.out.println("readyok");
                expect(input, args[0]);
                expect(input, "go movetime 500");
                if (args[1].equals("wait")) input.readLine();
                else System.out.println("bestmove " + args[1] + " ponder b8c6");
            }
        }

        private static void expect(BufferedReader input, String command) throws IOException {
            if (!command.equals(input.readLine())) throw new IOException("Unexpected engine command.");
        }
    }
}
