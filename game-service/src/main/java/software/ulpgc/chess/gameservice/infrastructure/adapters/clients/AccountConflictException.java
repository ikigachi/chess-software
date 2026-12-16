package software.ulpgc.chess.gameservice.infrastructure.adapters.clients;

public final class AccountConflictException extends IllegalArgumentException {
    public AccountConflictException() {
        super("An account already exists for this username or player.");
    }
}
