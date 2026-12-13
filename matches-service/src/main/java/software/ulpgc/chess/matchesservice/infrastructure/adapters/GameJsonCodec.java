package software.ulpgc.chess.matchesservice.infrastructure.adapters;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import software.ulpgc.chess.application.domain.model.*;
import software.ulpgc.chess.matchesservice.application.domain.model.MatchCreation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;

final class GameJsonCodec {
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    String writeCreationRequest(MatchCreation reservation) {
        User creator = reservation.creator();
        return gson.toJson(new CreationRequest(reservation.operationKey(), reservation.code(), creator.id(), creator.name()));
    }

    String writeCoordinatedGameRequest(MatchCreation reservation) {
        User creator = reservation.creator();
        String legacyName = reservation.reservedAt() == null ? creator.name() : null;
        return gson.toJson(new CoordinatedGameRequest(reservation.operationKey(), creator.id(), reservation.code(), legacyName));
    }

    String writeBlackAssignment(RecordedMatch match, User player) {
        return gson.toJson(new BlackAssignment(match.white().id(), player.id()));
    }

    String writeEntryRequest(String code, String gameId, User player) {
        return gson.toJson(new EntryRequest(code, player.id(), player.name(), gameId));
    }

    String readErrorMessage(byte[] body) throws IOException {
        return readRequiredString(gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class), "message");
    }

    Room readRoom(byte[] body) throws IOException {
        return readRoom(gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class));
    }

    GameWithSeats readInternalGame(byte[] body) throws IOException {
        JsonObject fields = gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
        String id = readRequiredString(fields, "id");
        String whiteId = readRequiredString(fields, "whiteId");
        if (!fields.has("blackId")) throw new IOException("Game response has no Black participant identifier.");
        String blackId = fields.get("blackId").isJsonNull() ? null : readRequiredString(fields, "blackId");
        return new GameWithSeats(readGame(id, fields, blackId != null), whiteId, blackId);
    }

    RecordedMatch readCreatedMatch(byte[] body) throws IOException {
        JsonObject response = gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
        Room room = readRoom(response);
        return new RecordedMatch(room.code(), room.game().id(), room.white(), room.black(),
                Instant.parse(readRequiredString(response, "createdAt")));
    }

    RecordedMatch readRecordedMatch(byte[] body) throws IOException {
        JsonObject match = gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
        String code = readRequiredString(match, "code");
        String gameId = readRequiredString(match, "gameId");
        User white = readUser(readRequiredObject(match, "white"));
        return new RecordedMatch(code, gameId, white, readBlackParticipant(match),
                Instant.parse(readRequiredString(match, "createdAt")));
    }

    private Room readRoom(JsonObject fields) throws IOException {
        String id = readRequiredString(fields, "id");
        JsonObject room = readRequiredObject(fields, "room");
        User white = readUser(readRequiredObject(room, "white"));
        User black = readBlackParticipant(room);
        return new Room(readRequiredString(room, "code"), white, black, readGame(id, room, black != null));
    }

    private Game readGame(String id, JsonObject fields, boolean hasBlack) throws IOException {
        var history = fields.get("moves");
        if (history == null || !history.isJsonArray()) throw new IOException("Game response has no move history.");
        var moves = new ArrayList<Move>();
        for (var element : history.getAsJsonArray()) {
            if (!element.isJsonObject()) throw new IOException("Game response contains an invalid move.");
            JsonObject move = element.getAsJsonObject();
            var value = move.get("promotion");
            Promotion promotion = value == null || value.isJsonNull() ? null
                    : Promotion.valueOf(capitalize(readRequiredString(move, "promotion")));
            moves.add(new Move(Square.at(readRequiredString(move, "from")), Square.at(readRequiredString(move, "to")), promotion));
        }
        if (!hasBlack && !moves.isEmpty()) throw new IOException("Game has moves without a Black participant.");
        return Game.replay(id, moves);
    }

    private User readBlackParticipant(JsonObject room) throws IOException {
        if (!room.has("black")) throw new IOException("Game response has no Black participant field.");
        return room.get("black").isJsonNull() ? null : readUser(readRequiredObject(room, "black"));
    }

    private String capitalize(String name) {
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.substring(0, 1).toUpperCase(Locale.ROOT) + normalized.substring(1);
    }

    private User readUser(JsonObject fields) throws IOException {
        return new User(readRequiredString(fields, "id"), readRequiredString(fields, "name"));
    }

    private JsonObject readRequiredObject(JsonObject fields, String name) throws IOException {
        var value = fields == null ? null : fields.get(name);
        if (value == null || !value.isJsonObject()) throw new IOException("Game response has no valid " + name + ".");
        return value.getAsJsonObject();
    }

    private String readRequiredString(JsonObject fields, String name) throws IOException {
        var value = fields == null ? null : fields.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IOException("Game response has no valid " + name + ".");
        return value.getAsString();
    }

    private record CreationRequest(String operationKey, String code, String playerId, String name) {}
    private record CoordinatedGameRequest(String operationKey, String whiteId, String roomCode, String whiteName) {}
    private record BlackAssignment(String whiteId, String blackId) {}
    private record EntryRequest(String code, String playerId, String name, String gameId) {}
}
