package software.ulpgc.chess.gameservice.infrastructure.adapters;

import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;
import software.ulpgc.chess.gameservice.application.ports.RoomCreationStore;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreation;
import software.ulpgc.chess.gameservice.application.domain.model.RoomCreationConflictException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class InMemoryRoomRepository implements RoomRepository, RoomCreationStore, GameHistoryWriter {
    private final Map<String, Room> rooms = new HashMap<>();
    private final Map<String, RoomCreation> creations = new HashMap<>();

    @Override
    public synchronized Optional<Room> findByCode(String code) {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("Room code cannot be empty");
        return Optional.ofNullable(rooms.get(code));
    }

    @Override
    public synchronized void save(Room room) {
        if (room == null)
            throw new IllegalArgumentException("Room cannot be null");
        Room stored = rooms.get(room.code());
        String gameId = room.game().id();
        if (stored == null ? gameIdIsInUse(gameId) : !stored.game().id().equals(gameId))
            throw new IllegalStateException("The room code or game identifier does not match the stored room.");
        rooms.put(room.code(), room);
    }

    @Override public synchronized boolean saveGameIfCurrent(Room expected, Game updated) {
        if (!expected.game().id().equals(updated.id())) throw new IllegalArgumentException("The game identifier cannot change.");
        if (!expected.equals(rooms.get(expected.code()))) return false;
        rooms.put(expected.code(), new Room(expected.code(), expected.white(), expected.black(), updated));
        return true;
    }

    @Override public synchronized Room createOnce(RoomCreation creation) {
        if (creation == null) throw new IllegalArgumentException("Room creation cannot be null.");
        RoomCreation previous = creations.get(creation.operationKey());
        if (previous != null) {
            if (!previous.equals(creation))
                throw new RoomCreationConflictException("Creation key was already used for a different request.");
            Room stored = rooms.get(previous.room().code());
            creation.validateStoredRoom(stored);
            return stored;
        }
        Room room = creation.room();
        if (rooms.containsKey(room.code()) || gameIdIsInUse(room.game().id()))
            throw new RoomCreationConflictException("The room code or game identifier is already in use.");
        rooms.put(room.code(), room);
        creations.put(creation.operationKey(), creation);
        return room;
    }

    private boolean gameIdIsInUse(String gameId) {
        return rooms.values().stream().anyMatch(room -> room.game().id().equals(gameId));
    }
}
