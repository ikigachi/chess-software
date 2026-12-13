package software.ulpgc.chess.matchesservice.application.usecases;

import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.application.domain.model.RecordedMatch;
import software.ulpgc.chess.matchesservice.application.ports.GameRoomEntry;
import software.ulpgc.chess.matchesservice.application.ports.MatchCatalog;

import java.util.Locale;
import java.util.Objects;

public final class EnterMatchUseCase {
    private final GameRoomEntry games;
    private final MatchCatalog catalog;

    public EnterMatchUseCase(GameRoomEntry games, MatchCatalog catalog) {
        this.games = Objects.requireNonNull(games);
        this.catalog = Objects.requireNonNull(catalog);
    }

    public RecordedMatch execute(String code, User player) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Enter the room code.");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.length() > 30) throw new IllegalArgumentException("The room code is too long.");
        if (player == null) throw new IllegalArgumentException("Enter the player.");
        var reservation = catalog.reserveEntry(normalized, player).orElse(null);
        RecordedMatch room;
        try {
            room = reservation == null
                    ? games.enter(normalized, null, player)
                    : games.enter(normalized, reservation.gameId(), reservation.player());
        } catch (GameRoomEntry.EntryRejected rejected) {
            if (reservation != null) catalog.releaseEntry(normalized, reservation.player());
            throw rejected;
        }
        if (room == null || !normalized.equals(room.code()) || !room.hasPlayer(player))
            throw new IllegalStateException("The game response does not confirm room entry.");
        if (reservation != null && !reservation.gameId().equals(room.gameId()))
            throw new IllegalStateException("The game response belongs to a different match.");
        catalog.record(room);
        return room;
    }

}
