package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import io.javalin.http.Context;
import software.ulpgc.chess.application.domain.model.User;
import software.ulpgc.chess.gameservice.application.ports.AccountAuthentication;
import software.ulpgc.chess.gameservice.application.ports.PlayerIdentity;
import software.ulpgc.chess.gameservice.application.usecases.AccountAccessUseCases;
import software.ulpgc.chess.gameservice.infrastructure.adapters.web.BrowserSessionStore.SavedSession;
import software.ulpgc.chess.gameservice.infrastructure.adapters.persistence.SqliteDatabase;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class BrowserSessions {
    private static final long SESSION_TIMEOUT = Duration.ofHours(8).toMillis();
    private static final long PRESENCE_TIMEOUT = Duration.ofSeconds(15).toMillis();
    private final BrowserSessionStore store;
    private final PlayerIdentity players;
    private final AccountAccessUseCases accounts;
    private final Clock clock;

    public BrowserSessions(PlayerIdentity players, AccountAccessUseCases accounts) {
        this(players, accounts, Clock.systemUTC());
    }

    public BrowserSessions(PlayerIdentity players, AccountAccessUseCases accounts, Clock clock) {
        this(players, accounts, clock, new InMemoryBrowserSessionStore());
    }

    public BrowserSessions(PlayerIdentity players, AccountAccessUseCases accounts, SqliteDatabase database, String encryptionKey) {
        this(players, accounts, Clock.systemUTC(), new SqliteBrowserSessionStore(database, encryptionKey));
    }

    BrowserSessions(PlayerIdentity players, AccountAccessUseCases accounts, Clock clock, BrowserSessionStore store) {
        this.players = Objects.requireNonNull(players);
        this.accounts = Objects.requireNonNull(accounts);
        this.clock = Objects.requireNonNull(clock);
        this.store = Objects.requireNonNull(store);
    }

    Session getOrCreateSession(Context context) {
        Session session = prepareControlSession(context);
        resolvePlayer(context, session);
        markSessionActive(session);
        acceptControlSession(context, session);
        return session;
    }

    Session prepareControlSession(Context context) {
        store.removeExpired(clock.millis() - SESSION_TIMEOUT);
        String cookie = readCookie(context, "regalia");
        String credential = isCanonicalSessionCredential(cookie) ? cookie : UUID.randomUUID().toString();
        return store.find(credential).map(Session::new).orElseGet(() -> new Session(credential));
    }

    void acceptControlSession(Context context, Session session) {
        session.lastSeen = clock.millis();
        saveSession(session);
        if (!session.credential.equals(readCookie(context, "regalia"))) setGuestCookie(context, session.credential);
    }

    Optional<Session> findControlSession(Context context) {
        String credential = readCookie(context, "regalia");
        if (credential == null) return Optional.empty();
        return store.find(credential)
                .filter(session -> clock.millis() - session.lastSeen() <= SESSION_TIMEOUT)
                .map(Session::new);
    }

    Optional<Session> findActiveSession(Context context) {
        Optional<Session> session = findControlSession(context);
        session.ifPresent(value -> refreshStoredIdentity(context, value));
        return session;
    }

    Session verifyRoomSelection(Context context, Session expected, String token, User player, String previousCode, String targetCode) {
        Session current = verifyActivePlayer(context, expected, token, player);
        if (!Objects.equals(current.code, previousCode) && !targetCode.equals(current.code))
            throw new IllegalStateException("The selected room changed during the request.");
        return current;
    }

    Session verifyActivePlayer(Context context, Session expected, String token, User player) {
        Session session = findControlSession(context).orElseThrow(SecurityException::new);
        if (!session.credential.equals(expected.credential) || !session.token.equals(token)) throw new SecurityException();
        refreshStoredIdentity(context, session);
        if (!session.token.equals(token) || !session.user.id().equals(player.id())) throw new SecurityException();
        return session;
    }

    private void refreshStoredIdentity(Context context, Session session) {
        SavedSession before = session.snapshot();
        resolvePlayer(context, session);
        SavedSession after = session.snapshot();
        if (!after.equals(before)) saveSession(session);
    }

    void resolvePlayer(Context context, Session session) {
        String accountToken = readCookie(context, "regalia-account");
        if (accountToken == null) {
            if (session.accountToken != null) throw new SecurityException("Sign in again or explicitly sign out.");
            User user = session.user == null ? players.resolve(session.credential) : session.user;
            accounts.requireGuestAccess(user);
            session.user = user;
            return;
        }
        if (session.accountToken != null && !session.accountToken.equals(accountToken))
            throw new SecurityException("Account session has changed. Sign in again.");
        if (!accountToken.matches("[A-Za-z0-9_-]{43}")) throw new SecurityException("Invalid account session.");
        var identity = accounts.resumeAccount(accountToken);
        if (!identity.expiresAt().isAfter(clock.instant())) throw new SecurityException("Account session has expired.");
        if (session.accountToken != null && session.user != null && !session.user.id().equals(identity.playerId()))
            throw new IllegalStateException("Authentication service changed the session identity.");
        boolean samePlayer = session.user != null && session.user.id().equals(identity.playerId());
        User user = new User(identity.playerId(), samePlayer ? session.user.name() : "Guest");
        if (session.accountToken == null) {
            session.token = UUID.randomUUID().toString();
            if (!samePlayer) session.code = null;
        }
        session.user = user;
        session.accountToken = accountToken;
    }

    Session acceptLogin(Context context, Session previous, AccountAuthentication.Grant grant) {
        long maxAge = Duration.between(clock.instant(), grant.identity().expiresAt()).toSeconds();
        if (maxAge <= 0) throw new IllegalStateException("Authentication service issued an expired session.");
        Session session = new Session(UUID.randomUUID().toString());
        boolean samePlayer = previous.user != null && previous.user.id().equals(grant.identity().playerId());
        session.user = new User(grant.identity().playerId(), samePlayer ? previous.user.name() : "Guest");
        session.code = samePlayer ? previous.code : null;
        session.accountToken = grant.token();
        markSessionActive(session);
        replaceSession(previous, session);
        setGuestCookie(context, session.credential);
        context.addHeader("Set-Cookie", "regalia-account=" + grant.token() + "; Path=/; HttpOnly; SameSite=Lax; Max-Age="
                + maxAge + secureAttribute(context));
        return session;
    }

    Session discardAccount(Context context, Session previous) {
        Session session = new Session(UUID.randomUUID().toString());
        session.lastSeen = clock.millis();
        replaceSession(previous, session);
        setGuestCookie(context, session.credential);
        context.addHeader("Set-Cookie", "regalia-account=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0" + secureAttribute(context));
        return session;
    }

    String accountToken(Context context) { return readCookie(context, "regalia-account"); }

    void selectRoom(Session session, User player, String code) {
        session.user = player;
        session.code = code;
        saveSession(session);
    }

    void clearRoomSelection(Session session) {
        session.code = null;
        markSessionActive(session);
        saveSession(session);
    }

    void updateSessionProfile(Session session, User profile) {
        session.user = profile;
        markSessionActive(session);
        saveSession(session);
    }

    private void saveSession(Session session) {
        String revision = UUID.randomUUID().toString();
        store.save(session.snapshot(), revision);
        session.revision = revision;
    }

    private void replaceSession(Session previous, Session session) {
        String revision = UUID.randomUUID().toString();
        store.replace(previous.snapshot(), session.snapshot(), revision);
        session.revision = revision;
    }

    void markSessionActive(Session session) {
        session.lastSeen = clock.millis();
        session.lastActive = session.lastSeen;
    }

    boolean isPresent(String code, User user) {
        return user != null && store.isPresent(code, user.id(), clock.millis() - PRESENCE_TIMEOUT);
    }

    private void setGuestCookie(Context context, String credential) {
        context.addHeader("Set-Cookie", "regalia=" + credential + "; Path=/; HttpOnly; SameSite=Lax" + secureAttribute(context));
    }

    private String secureAttribute(Context context) { return context.req().isSecure() ? "; Secure" : ""; }

    private String readCookie(Context context, String name) {
        String header = context.header("Cookie");
        String value = null;
        if (header != null) for (String part : header.split(";")) {
            String[] pair = part.strip().split("=", 2);
            if (pair.length != 2 || !pair[0].equals(name)) continue;
            String candidate = pair[1];
            if (candidate.length() >= 2 && candidate.startsWith("\"") && candidate.endsWith("\""))
                candidate = candidate.substring(1, candidate.length() - 1);
            if (value != null && !value.equals(candidate)) throw new SecurityException("Ambiguous session cookie.");
            value = candidate;
        }
        return value;
    }

    private static boolean isCanonicalSessionCredential(String value) {
        if (value == null || value.length() != 36) return false;
        try { return value.equals(UUID.fromString(value).toString()); }
        catch (IllegalArgumentException exception) { return false; }
    }

    static final class Session {
        private String token;
        private final String credential;
        private User user;
        private String accountToken;
        private String code;
        private long lastSeen;
        private long lastActive;
        private String revision;

        private Session(String credential) {
            this.credential = Objects.requireNonNull(credential);
            token = UUID.randomUUID().toString();
        }

        private Session(SavedSession saved) {
            credential = saved.credential();
            token = saved.token();
            user = saved.user();
            accountToken = saved.accountToken();
            code = saved.code();
            lastSeen = saved.lastSeen();
            lastActive = saved.lastActive();
            revision = saved.revision();
        }

        private SavedSession snapshot() {
            return new SavedSession(credential, token, user, accountToken, code, lastSeen, lastActive, revision);
        }

        String token() { return token; }
        String credential() { return credential; }
        User user() { return user; }
        String accountToken() { return accountToken; }
        String code() { return code; }
    }
}
