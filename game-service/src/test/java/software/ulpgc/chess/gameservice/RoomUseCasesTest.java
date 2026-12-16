package software.ulpgc.chess.gameservice;

import org.junit.jupiter.api.Test;
import software.ulpgc.chess.application.domain.model.Color;
import software.ulpgc.chess.application.domain.model.Game;
import software.ulpgc.chess.application.domain.model.GameWithSeats;
import software.ulpgc.chess.application.domain.model.Move;
import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.BlackSeatWriter;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;
import software.ulpgc.chess.gameservice.application.ports.GameHistoryWriter;
import software.ulpgc.chess.gameservice.application.usecases.CreateRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.GetRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.JoinRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.EnterRoomUseCase;
import software.ulpgc.chess.gameservice.application.usecases.MoveUseCase;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.InMemoryRoomRepository;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static software.ulpgc.chess.application.domain.model.Square.at;

class RoomUseCasesTest {
    @Test
    void generatedRoomCodesAreUniqueAndStored() {
        RoomRepository repository = new InMemoryRoomRepository();
        CreateRoomUseCase create = new CreateRoomUseCase(repository);
        User user = new User("creator", "Alice");
        Room first = create.execute(user);
        Room second = create.execute(user);
        assertTrue(first.code().matches("[A-F0-9]{6}"));
        assertNotEquals(first.code(), second.code());
        assertEquals(first, repository.findByCode(first.code()).orElseThrow());
        assertEquals(second, repository.findByCode(second.code()).orElseThrow());
    }

    private final InMemoryRoomRepository repository = new InMemoryRoomRepository();
    private final CreateRoomUseCase create = new CreateRoomUseCase(repository);
    private final GetRoomUseCase get = new GetRoomUseCase(repository);
    private final JoinRoomUseCase join = new JoinRoomUseCase(repository, repository);
    private final MoveUseCase move = new MoveUseCase(repository);
    private final User white = new User("white", "Ana");
    private final User black = new User("black", "Luis");
    private final Move first = new Move(at("e2"), at("e4"));
    private final Move second = new Move(at("e7"), at("e5"));

    @Test
    void createsJoinsMovesAndRetrievesSharedRoom() {
        Room waiting = create.execute("room-1", white);
        assertSame(waiting, get.execute("room-1"));
        Room ready = join.execute("room-1", black);
        Game afterWhite = move.execute(GameWithSeats.from(ready), white.id(), first);
        Game afterBlack = move.execute(GameWithSeats.from(get.execute("room-1")), black.id(), second);

        assertEquals(new Room(ready.code(), white, black, afterBlack), get.execute("room-1"));
        assertEquals(List.of(first, second), afterBlack.moves());
        assertEquals(Color.White, afterBlack.turn());
        assertNull(waiting.black());
        assertTrue(ready.game().moves().isEmpty());
        assertEquals(List.of(first), afterWhite.moves());
    }

    @Test
    void duplicateCreationDoesNotReplaceExistingRoom() {
        create.execute("room-1", white);
        Room ready = join.execute("room-1", black);
        assertThrows(IllegalArgumentException.class, () -> create.execute("room-1", black));
        assertEquals(ready, get.execute("room-1"));
    }

    @Test
    void missingRoomsFailWithoutBeingCreated() {
        assertThrows(IllegalArgumentException.class, () -> get.execute("missing"));
        assertThrows(IllegalArgumentException.class, () -> join.execute("missing", black));
        assertTrue(repository.findByCode("missing").isEmpty());
    }

    @Test
    void repeatedIdentityAndThirdPlayerAreRejected() {
        Room waiting = create.execute("room-1", white);
        assertThrows(IllegalArgumentException.class,
                () -> join.execute("room-1", new User("white", "Alias")));
        assertSame(waiting, get.execute("room-1"));
        Room ready = join.execute("room-1", black);
        assertThrows(IllegalArgumentException.class,
                () -> join.execute("room-1", new User("third", "Eva")));
        assertEquals(ready, get.execute("room-1"));
    }

    @Test
    void movingBeforeSecondPlayerJoinsDoesNotChangeStoredRoom() {
        Room waiting = create.execute("room-1", white);
        assertThrows(IllegalArgumentException.class, () -> move.execute(GameWithSeats.from(waiting), white.id(), first));
        assertSame(waiting, get.execute("room-1"));
    }

    @Test
    void failedMovesDoNotChangeStoredStateOrHistory() {
        create.execute("room-1", white);
        Room ready = join.execute("room-1", black);
        var expected = GameWithSeats.from(ready);
        assertThrows(IllegalArgumentException.class, () -> move.execute(expected, black.id(), second));
        assertThrows(IllegalArgumentException.class, () -> move.execute(expected, "outsider", first));
        assertThrows(IllegalArgumentException.class,
                () -> move.execute(expected, white.id(), new Move(at("a3"), at("a4"))));
        assertThrows(IllegalArgumentException.class,
                () -> move.execute(expected, white.id(), new Move(at("a1"), at("a2"))));
        assertEquals(ready, get.execute("room-1"));
        Game afterWhite = move.execute(expected, white.id(), first);
        var next = GameWithSeats.from(get.execute("room-1"));
        assertThrows(IllegalArgumentException.class, () -> move.execute(next, white.id(), first));
        assertEquals(new Room(ready.code(), white, black, afterWhite), get.execute("room-1"));
        assertEquals(List.of(first), get.execute("room-1").game().moves());
    }

    @Test
    void invalidInputsDoNotChangeStoredRoom() {
        assertThrows(IllegalArgumentException.class, () -> create.execute("", white));
        assertThrows(IllegalArgumentException.class, () -> create.execute("room-1", null));
        assertTrue(repository.findByCode("room-1").isEmpty());
        create.execute("room-1", white);
        Room ready = join.execute("room-1", black);
        assertThrows(IllegalArgumentException.class, () -> join.execute("room-1", null));
        var expected = GameWithSeats.from(ready);
        assertThrows(IllegalArgumentException.class, () -> move.execute(expected, null, first));
        assertThrows(IllegalArgumentException.class, () -> move.execute(expected, white.id(), null));
        assertEquals(ready, get.execute("room-1"));
    }

    @Test
    void repositoryKeepsRoomsIndependentAndReplacesOnlyMatchingCode() {
        Room firstRoom = Room.create("one", white);
        Room secondRoom = Room.create("two", black);
        repository.save(firstRoom);
        repository.save(secondRoom);
        Room joined = firstRoom.join(black);
        repository.save(joined);
        assertSame(joined, repository.findByCode("one").orElseThrow());
        assertSame(secondRoom, repository.findByCode("two").orElseThrow());
        assertNull(firstRoom.black());
        assertTrue(new InMemoryRoomRepository().findByCode("one").isEmpty());
    }

    @Test
    void repositoryRejectsInvalidCodeAndNullRoom() {
        assertThrows(IllegalArgumentException.class, () -> repository.findByCode(null));
        assertThrows(IllegalArgumentException.class, () -> repository.findByCode(""));
        assertThrows(IllegalArgumentException.class, () -> repository.findByCode(" \t"));
        assertThrows(IllegalArgumentException.class, () -> repository.save(null));
    }

    @Test
    void useCasesAcceptAnotherRepositoryWithoutChanges() {
        SingleRoomRepository replacement = new SingleRoomRepository();
        new CreateRoomUseCase(replacement).execute("room-1", white);
        Room ready = new JoinRoomUseCase(replacement, replacement).execute("room-1", black);
        var play = new MoveUseCase(replacement);
        play.execute(GameWithSeats.from(ready), white.id(), first);
        Room stored = new GetRoomUseCase(replacement).execute("room-1");
        assertEquals(List.of(first), stored.game().moves());
        assertEquals(1, replacement.saves);
        assertEquals(1, replacement.seatSaves);
        assertEquals(1, replacement.gameSaves);
        assertThrows(IllegalArgumentException.class,
                () -> play.execute(GameWithSeats.from(stored), white.id(), first));
        assertEquals(1, replacement.saves);
        assertEquals(1, replacement.seatSaves);
        assertEquals(1, replacement.gameSaves);
    }

    @Test
    void enteringReopensMembershipWithoutSavingOrChangingHistory() {
        SingleRoomRepository replacement = new SingleRoomRepository();
        GetRoomUseCase lookup = new GetRoomUseCase(replacement);
        EnterRoomUseCase enter = new EnterRoomUseCase(lookup, new JoinRoomUseCase(replacement, replacement));
        Room waiting = new CreateRoomUseCase(replacement).execute("room-1", white);
        assertSame(waiting, enter.execute("room-1", new User(white.id(), "Alias")));
        assertEquals(1, replacement.saves);
        Room ready = enter.execute("room-1", black);
        assertEquals(black, ready.black());
        assertEquals(1, replacement.saves);
        assertEquals(1, replacement.seatSaves);
        Game updated = new MoveUseCase(replacement).execute(GameWithSeats.from(ready), white.id(), first);
        Room moved = new Room(ready.code(), white, black, updated);
        assertEquals(moved, enter.execute("room-1", white));
        assertEquals(moved, enter.execute("room-1", new User(black.id(), "Alias")));
        assertEquals(List.of(first), moved.game().moves());
        assertThrows(IllegalArgumentException.class,
                () -> enter.execute("room-1", new User("third", "Eva")));
        assertEquals(moved, lookup.execute("room-1"));
        assertEquals(1, replacement.saves);
        assertEquals(1, replacement.seatSaves);
        assertEquals(1, replacement.gameSaves);
    }

    @Test
    void enteringMissingRoomDoesNotCreateOrSaveAnything() {
        SingleRoomRepository replacement = new SingleRoomRepository();
        EnterRoomUseCase enter = new EnterRoomUseCase(new GetRoomUseCase(replacement), new JoinRoomUseCase(replacement, replacement));
        assertThrows(IllegalArgumentException.class, () -> enter.execute("missing", black));
        assertTrue(replacement.findByCode("missing").isEmpty());
        assertEquals(0, replacement.saves);
    }

    private static class SingleRoomRepository implements RoomRepository, GameHistoryWriter, BlackSeatWriter {
        private Room room;
        private int saves;
        private int gameSaves;
        private int seatSaves;

        @Override
        public Optional<Room> findByCode(String code) {
            if (code == null || code.isBlank())
                throw new IllegalArgumentException("Room code cannot be empty");
            return Optional.ofNullable(room).filter(value -> value.code().equals(code));
        }

        @Override
        public void save(Room room) {
            if (room == null) throw new IllegalArgumentException("Room cannot be null");
            this.room = room;
            saves++;
        }

        @Override public boolean assignBlackSeat(Room joinedRoom) {
            if (room == null || room.black() != null || !room.code().equals(joinedRoom.code())) return false;
            room = room.join(joinedRoom.black());
            seatSaves++;
            return true;
        }

        @Override public boolean saveGameIfCurrent(GameWithSeats expected, Game updated) {
            if (room == null || !expected.equals(GameWithSeats.from(room))) return false;
            room = new Room(room.code(), room.white(), room.black(), updated);
            gameSaves++;
            return true;
        }
    }
}
