package software.ulpgc.chess.gameservice.application.usecases;

import software.ulpgc.chess.application.domain.model.Room;
import software.ulpgc.chess.gameservice.application.ports.GameById;
import software.ulpgc.chess.gameservice.application.ports.MatchCatalogReader;
import software.ulpgc.chess.gameservice.application.ports.RoomRepository;

import java.util.Objects;
import java.util.Optional;

public class GetRoomUseCase {
    private final RoomRepository repository;
    private final MatchCatalogReader catalog;
    private final GameById games;

    public GetRoomUseCase(RoomRepository repository) {
        this(repository, null, null);
    }

    public GetRoomUseCase(RoomRepository repository, MatchCatalogReader catalog, GameById games) {
        this.repository = Objects.requireNonNull(repository);
        this.catalog = catalog;
        this.games = catalog == null ? null : Objects.requireNonNull(games);
    }

    public Room execute(String code) {
        return findLocalRoom(code)
                .or(() -> findInCatalog(code))
                .orElseThrow(() -> new IllegalArgumentException("Room not found: " + code));
    }

    public Optional<Room> findLocalRoom(String code) {
        return repository.findByCode(code);
    }

    public Room readConfirmedRoom(String code) {
        return catalog == null ? execute(code) : findInCatalog(code)
                .orElseThrow(() -> new IllegalStateException("The confirmed room is missing from the catalog."));
    }

    public Room readRoomForMove(String code) {
        var local = findLocalRoom(code);
        return local.filter(room -> room.game().id().equals(code))
                .or(() -> findInCatalog(code))
                .or(() -> local)
                .orElseThrow(() -> new IllegalArgumentException("Room not found: " + code));
    }

    private Optional<Room> findInCatalog(String code) {
        if (catalog == null || !code.matches("[A-Z0-9_-]{1,30}")) return Optional.empty();
        return catalog.findByCode(code).map(match -> {
            var stored = games.findByGameId(match.gameId())
                    .orElseThrow(() -> new IllegalStateException("The catalog game is unavailable."));
            String blackId = match.black() == null ? null : match.black().id();
            if (!stored.game().id().equals(match.gameId()) || !stored.whiteId().equals(match.white().id())
                    || !Objects.equals(stored.blackId(), blackId))
                throw new IllegalStateException("The game does not match the catalog entry.");
            return new Room(match.code(), match.white(), match.black(), stored.game());
        });
    }
}
