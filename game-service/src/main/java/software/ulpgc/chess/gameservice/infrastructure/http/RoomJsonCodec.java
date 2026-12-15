package software.ulpgc.chess.gameservice.infrastructure.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import software.ulpgc.chess.application.domain.model.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RoomJsonCodec {
    private final Gson gson = new GsonBuilder().serializeNulls().setStrictness(Strictness.STRICT).create();

    public String recordedMatch(Room room, Instant createdAt) {
        return gson.toJson(new RecordedMatchView(room.code(), room.game().id(), user(room.white()), user(room.black()), createdAt.toString()));
    }

    public String matchHistory(List<RecordedMatch> matches) {
        return gson.toJson(matches.stream().map(match -> new RecordedMatchView(match.code(), match.gameId(),
                user(match.white()), user(match.black()), match.createdAt().toString())).toList());
    }

    private record RecordedMatchView(String code, String gameId, UserView white, UserView black, String createdAt) {}

    public CreateRequest createRequest(String json) {
        JsonObject fields = parseJsonObject(json);
        String operationKey = readOptionalString(fields, "operationKey");
        if (fields.has("operationKey") && operationKey == null)
            throw new IllegalArgumentException("Expected a string for operationKey.");
        return new CreateRequest(readOptionalString(fields, "name"), readOptionalString(fields, "token"),
                operationKey, operationKey == null ? null : readOptionalString(fields, "code"));
    }

    public InternalRoomCommand parseInternalRoomCommand(String json) {
        JsonObject fields = parseJsonObject(json);
        String gameId = readOptionalString(fields, "gameId");
        if (fields.has("gameId") && gameId == null)
            throw new IllegalArgumentException("Expected a string for gameId.");
        return new InternalRoomCommand(readOptionalString(fields, "operationKey"), readOptionalString(fields, "code"),
                readOptionalString(fields, "playerId"), readOptionalString(fields, "name"), gameId);
    }

    public InternalGameCommand parseInternalGameCommand(String json) {
        JsonObject fields = parseJsonObject(json);
        String roomCode = readOptionalString(fields, "roomCode");
        String whiteName = readOptionalString(fields, "whiteName");
        if ((fields.has("roomCode") && roomCode == null) || (fields.has("whiteName") && (roomCode == null || whiteName == null)))
            throw new IllegalArgumentException("Invalid room information in game creation.");
        return new InternalGameCommand(readOptionalString(fields, "operationKey"), readOptionalString(fields, "whiteId"), roomCode, whiteName);
    }

    public InternalSeatCommand parseInternalSeatCommand(String json) {
        JsonObject fields = parseJsonObject(json);
        String whiteId = readOptionalString(fields, "whiteId");
        String blackId = readOptionalString(fields, "blackId");
        if (whiteId == null || whiteId.isBlank() || blackId == null || blackId.isBlank() || whiteId.equals(blackId))
            throw new IllegalArgumentException("Enter different White and Black player identifiers.");
        return new InternalSeatCommand(whiteId, blackId);
    }

    public RoomEntryRequest parseRoomEntryRequest(String json) {
        JsonObject fields = parseJsonObject(json);
        return new RoomEntryRequest(readOptionalString(fields, "code"), readOptionalString(fields, "name"),
                readOptionalString(fields, "token"));
    }

    public String readRoomViewToken(String json) {
        return readOptionalString(parseJsonObject(json), "token");
    }

    public String normalizeRoomCode(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Enter the room code.");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.length() > 30) throw new IllegalArgumentException("The room code is too long.");
        return normalized;
    }

    public MoveRequest moveRequest(String json) {
        JsonObject fields = parseJsonObject(json);
        return new MoveRequest(readOptionalString(fields, "from"), readOptionalString(fields, "to"),
                readOptionalString(fields, "promotion"), readOptionalString(fields, "token"));
    }

    public UpdatePlayerProfileRequest parsePlayerProfileUpdateRequest(String json) {
        JsonObject fields = parseJsonObject(json);
        return new UpdatePlayerProfileRequest(readOptionalString(fields, "name"), readOptionalString(fields, "token"));
    }

    private JsonObject parseJsonObject(String json) {
        try {
            JsonObject fields = gson.fromJson(json, JsonObject.class);
            if (fields == null) throw new IllegalArgumentException("Expected a JSON object.");
            return fields;
        } catch (JsonParseException exception) {
            throw new IllegalArgumentException("Invalid JSON request.", exception);
        }
    }

    private String readOptionalString(JsonObject fields, String name) {
        var value = fields.get(name);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Expected a string for " + name + ".");
        return value.getAsString();
    }

    public record CreateRequest(String name, String token, String operationKey, String code) {}
    public record InternalRoomCommand(String operationKey, String code, String playerId, String name, String gameId) {}
    public record InternalGameCommand(String operationKey, String whiteId, String roomCode, String whiteName) {}
    public record InternalSeatCommand(String whiteId, String blackId) {}
    public record RoomEntryRequest(String code, String name, String token) {}
    public record MoveRequest(String from, String to, String promotion, String token) {
        public Move toMove() {
            return new Move(Square.at(from), Square.at(to), parsePromotion());
        }

        private Promotion parsePromotion() {
            if (promotion == null) return null;
            return switch (promotion.strip().toLowerCase(Locale.ROOT)) {
                case "queen" -> Promotion.Queen;
                case "rook" -> Promotion.Rook;
                case "bishop" -> Promotion.Bishop;
                case "knight" -> Promotion.Knight;
                default -> throw new IllegalArgumentException("Choose a queen, rook, bishop, or knight for promotion.");
            };
        }
    }
    public record UpdatePlayerProfileRequest(String name, String token) {}

    public String serializePlayerProfile(User player, String token) {
        return gson.toJson(new PlayerProfileResponse(user(player), token));
    }

    public String snapshot(Room room, User viewer, String token, String message, boolean whiteConnected, boolean blackConnected) {
        Board board = room == null ? Board.initial() : room.game().state().board();
        PresenceView presence = room == null ? null : new PresenceView(whiteConnected, blackConnected);
        return gson.toJson(new Snapshot(user(viewer), roomView(room), pieces(board), presence, token, message));
    }

    public String game(Room room) {
        return gson.toJson(gameSnapshot(room));
    }

    public String internalGame(GameWithSeats storedGame) {
        Game game = storedGame.game();
        return gson.toJson(new InternalGameView(game.id(), storedGame.whiteId(), storedGame.blackId(),
                game.moves().stream().map(this::moveView).toList()));
    }

    public String createdRoom(Room room, Instant createdAt) {
        var response = gson.toJsonTree(gameSnapshot(room)).getAsJsonObject();
        response.addProperty("createdAt", createdAt.toString());
        return gson.toJson(response);
    }

    private GameSnapshot gameSnapshot(Room room) {
        return new GameSnapshot(room.game().id(), roomView(room), pieces(room.game().state().board()));
    }

    private Map<String, String> pieces(Board board) {
        Map<String, String> pieces = new LinkedHashMap<>();
        board.pieces().forEach((square, piece) -> pieces.put(square.coordinate(), piece.name()));
        return pieces;
    }

    public String error(String message) {
        return error(message, null);
    }

    public String error(String message, String token) {
        return gson.toJson(new ErrorResponse(message, token));
    }

    private RoomView roomView(Room room) {
        if (room == null) return null;
        Game game = room.game();
        State state = game.state();
        return new RoomView(room.code(), state.turn().name(), state.isInCheck(), state.winner().map(Color::name).orElse(null),
                state.isStalemate(), user(room.white()), user(room.black()), game.moves().stream().map(this::moveView).toList());
    }

    private MoveView moveView(Move move) {
        String promotion = move.promotion() == null ? null : move.promotion().name().toLowerCase(Locale.ROOT);
        return new MoveView(move.from().coordinate(), move.to().coordinate(), promotion);
    }

    private UserView user(User user) {
        return user == null ? null : new UserView(user.id(), user.name());
    }

    private record Snapshot(UserView viewer, RoomView room, Map<String, String> pieces, PresenceView presence,
                            String token, String message) {}
    private record GameSnapshot(String id, RoomView room, Map<String, String> pieces) {}
    private record InternalGameView(String id, String whiteId, String blackId, List<MoveView> moves) {}
    private record PresenceView(boolean whiteConnected, boolean blackConnected) {}
    private record UserView(String id, String name) {}
    private record RoomView(String code, String turn, boolean inCheck, String winner, boolean stalemate,
                            UserView white, UserView black, List<MoveView> moves) {}
    private record MoveView(String from, String to, String promotion) {}
    private record ErrorResponse(String message, String token) {}
    private record PlayerProfileResponse(UserView profile, String token) {}
}
