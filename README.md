<h1 align="center">Chess Software · Regalia</h1>

<p align="center">
  <strong>Play chess in the browser</strong><br>
  Share a room code, play a friend or challenge Stockfish, and reopen a saved game.
</p>

<p align="center">
  <img alt="Java 27" src="https://img.shields.io/badge/Java-27-E76F00?style=flat-square">
  <img alt="Maven 3.10.0" src="https://img.shields.io/badge/Maven-3.10.0-C71A36?style=flat-square">
  <img alt="Javalin 7.2.4" src="https://img.shields.io/badge/Javalin-7.2.4-1769AA?style=flat-square">
  <img alt="Gson 2.14.0" src="https://img.shields.io/badge/Gson-2.14.0-6A49B9?style=flat-square">
  <img alt="SQLite JDBC 3.54.1.0" src="https://img.shields.io/badge/SQLite_JDBC-3.54.1.0-23658A?style=flat-square">
  <img alt="NGINX 1.30.6" src="https://img.shields.io/badge/NGINX-1.30.6-167D46?style=flat-square">
  <img alt="Docker Compose 5.6.0" src="https://img.shields.io/badge/Docker_Compose-5.6.0-176CB3?style=flat-square">
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#play-a-game">Play a game</a> ·
  <a href="#system-architecture">Architecture</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#verification">Tests</a>
</p>

## Table of contents

| # | Section | # | Section |
| :---: | --- | :---: | --- |
| 1 | [Quick start](#quick-start) | 6 | [HTTP contract](#http-contract) |
| 2 | [Play a game](#play-a-game) | 7 | [Data model and persistence](#data-model-and-persistence) |
| 3 | [Build and configuration](#build-and-configuration) | 8 | [Design contribution](#design-contribution) |
| 4 | [System architecture](#system-architecture) | 9 | [Screenshots](#screenshots) |
| 5 | [Hexagonal architecture](#hexagonal-architecture) | 10 | [Verification](#verification) |

## Quick start

Regalia connects two players through a shared room code. Each browser displays the board and move list.
The Java backend checks who can move, validates each turn and saves the game so either player can return later.

You need Docker Desktop running Linux containers, PowerShell and a free local port `8080`.
Docker builds the Java services and bundles Stockfish 19. Run these commands from the repository root
in one PowerShell window.

```powershell
$env:REGALIA_MATCHES_TOKEN = [guid]::NewGuid().ToString('N')
$env:REGALIA_GAME_GATEWAY_TOKEN = [guid]::NewGuid().ToString('N')
$browserSessionKey = New-Object byte[] 32
$sessionKeyGenerator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$sessionKeyGenerator.GetBytes($browserSessionKey)
$sessionKeyGenerator.Dispose()
$env:REGALIA_BROWSER_SESSION_KEY = [Convert]::ToBase64String($browserSessionKey)
docker compose config --quiet
docker compose up --build -d
docker compose exec nginx nginx -t
```

Open [Regalia at 127.0.0.1:8080](http://127.0.0.1:8080). NGINX serves the frontend and forwards API calls
to the backend. If the board is still connecting, check `docker compose ps` and `docker compose logs`.
On first startup, authentication may restart while registration prepares the shared database.

Keep this PowerShell window open for the remaining commands. Reuse the same `REGALIA_BROWSER_SESSION_KEY`
when recreating containers to recover stored sessions. Keep all three values private.

| Task | PowerShell command |
| --- | --- |
| Use port 8090 instead | Set `$env:REGALIA_PORT = '8090'` before starting Compose |
| Inspect service health | `docker compose exec -T consul wget -qO- http://127.0.0.1:8500/v1/agent/checks` |
| Stop the application and keep saved games | `docker compose down` |
| Start it again with the same volumes | `docker compose up -d` |

## Play a game

### Two players on one computer

Use a normal browser window for Alice and a private window for Bob. Two regular tabs share cookies
and would act as the same player.

1. In Alice's window, open **Room**, enter `Alice` in **Name for this room** and select **Create a room**.
   Alice plays White. Copy the six-character code under **Your room code**.
2. In Bob's window, open **Room**, enter `Bob` and paste the code into **Room code**.
   Select **Join a room**. Bob takes Black. A third player cannot take either occupied seat.
3. Click a piece and then its destination. Try `e2 → e4`, `e7 → e5` and `g1 → f3` in turn.
   Both windows should show three moves under **Moves**, with Black to play.
4. Open **History** and select the room. The saved position and move list open in a read-only dialog.
   The current room stays selected when you close it.

**Reconnect.** Use **Stop viewing this room** to leave the board. Rejoin with the same code and browser
identity to recover your seat. The browser polls `GET /api/state` every two seconds while viewing a room.
After about 15 seconds without activity, the other player sees a disconnection notice. Both seats stay reserved.

**Play Stockfish.** In **Room**, enter a name and select **Play Stockfish**. You play White.
After `e2 → e4`, **Moves** should show your move and the engine's reply. If your move ends the game,
only that move is saved. Keep the duel code to reopen it. **History** lists coordinated multiplayer rooms.

### Profiles and accounts

- **Room** lets you save a public profile name or choose a name just for this game. Earlier matches keep
  the names recorded when each player joined.
- **Account** lets a guest create an account and then sign in. Usernames accept 3–40 ASCII letters,
  digits, dots, underscores or hyphens and are stored in lowercase. Passwords accept 15–128 Unicode characters.
- To return from another browser, sign in and enter the saved code. **Sign out** starts a new guest identity.
  **Deactivate my account** requires confirmation and the password. It blocks account access and preserves past games.
- If the connection fails during an account change, use **Check session** before retrying.
  For an uncertain profile update, use **Load saved name**.

### Rules and limits

The server checks seat ownership, turns, piece movement, blocked paths, captures and king safety.
It reports check, checkmate and stalemate. Castling requires the appropriate rights, a clear path and
safe king squares. Move the king two squares toward its rook to castle. En passant is available on the
immediate reply to a double pawn step. Promotion offers queen, rook, bishop or knight and defaults to queen
when the API receives no choice.

Automatic draw detection covers stalemate. Repetition, the fifty-move rule, insufficient material and
clock timeouts are outside the implemented rules. The board updates through HTTP polling, so a remote
move may take a refresh cycle to appear.

## Build and configuration

The [root Maven project](pom.xml) builds eight modules. The [Dockerfile](Dockerfile) packages the five
Java services separately. [Compose](compose.yaml) mounts the static frontend into NGINX and supplies each
service with its database and network configuration.

| Tool or dependency | Version | Purpose |
| --- | --- | --- |
| JDK and Java runtime | 27 | Compile and run the Java services |
| Maven | 3.10.0 in Docker, 3.9.16 in IntelliJ | Build modules and run tests |
| Javalin / Gson | 7.2.4 / 2.14.0 | HTTP routing and JSON |
| SQLite JDBC / Password4j | 3.54.1.0 / 1.8.4 | SQLite access and Argon2id password hashing |
| SLF4J Simple / JUnit Jupiter | 2.0.20 / 5.11.4 | Server logs and Java tests |
| Node.js | 24.20.0 | Frontend tests |
| Docker Compose / NGINX | 5.6.0 / 1.30.6-alpine | Local deployment and reverse proxy |
| Consul / Stockfish | 1.22.7 / 19 | Service discovery and computer opponent |

### Run the backend independently

To run the Java containers without the web interface, generate the three environment values from
[Quick start](#quick-start) and start the backend from the repository root.

```powershell
docker compose up --build -d player-service register-service authentication-service game-service matches-service
```

Start the web interface with `docker compose up -d nginx`. NGINX reads the files in
[chess-frontend](chess-frontend/src/main/resources/web) directly. Only its web port is published to the host.

<details>
<summary>Run the Java services in IntelliJ with JDK 27</summary>

Open the root `pom.xml`, reload Maven and run `mvn compile` from the repository root.
Use the same directory as the working directory for each `Main` class. Direct runs bind to `127.0.0.1`
and use SQLite files under `.regalia/`, separate from the Docker volumes.

| Start order | Entry point | Port | Default database |
| :---: | --- | ---: | --- |
| 1 | [player-service](player-service/src/main/java/software/ulpgc/chess/playerservice/Main.java) | 8082 | `players.sqlite` |
| 2 | [register-service](register-service/src/main/java/software/ulpgc/chess/registerservice/Main.java) | 8083 | `accounts.sqlite` |
| 3 | [authentication-service](authentication-service/src/main/java/software/ulpgc/chess/authenticationservice/Main.java) | 8084 | `accounts.sqlite` |
| 4 | [game-service](game-service/src/main/java/software/ulpgc/chess/gameservice/Main.java) | 8081 | `rooms.sqlite` |
| 5 | [matches-service](matches-service/src/main/java/software/ulpgc/chess/matchesservice/Main.java) | 8085 | `matches.sqlite` |

For coordinated rooms and **History**, set the same two distinct service tokens from Quick start in the
game and matches run configurations. Set `REGALIA_MATCHES_ORIGIN=http://127.0.0.1:8085` in game-service.
Without that origin, game-service creates rooms locally. To play against a local engine, set
`REGALIA_STOCKFISH_PATH` to the executable in the game-service configuration.

Check `GET http://127.0.0.1:8081/health` for `204`. With an existing room code, the direct matches API
at `GET http://127.0.0.1:8085/matches/ABC123` returns the participants, game ID, creation time, turn,
result and move count.

</details>

<details>
<summary>Run two replicas each of game-service and matches-service</summary>

Use the same PowerShell environment and session key as in Quick start. The
[replica configuration](compose.replicas.yaml) shares each service's SQLite volume across its instances.

```powershell
docker compose -f compose.yaml -f compose.replicas.yaml up --build -d
docker compose -f compose.yaml -f compose.replicas.yaml exec -T nginx nginx -t
docker compose -f compose.yaml -f compose.replicas.yaml exec -T consul wget -qO- "http://127.0.0.1:8500/v1/health/service/game-service?passing"
docker compose -f compose.yaml -f compose.replicas.yaml exec -T consul wget -qO- "http://127.0.0.1:8500/v1/health/service/matches-service?passing"
```

Each replica uses `REGALIA_CONSUL_URL` and a distinct `REGALIA_CONSUL_INSTANCE` to register itself and
restore its registration after a Consul restart. [NGINX](infrastructure/nginx/consul-routing.conf) resolves
healthy instances through Consul DNS. Its internal listeners use ports 8081 and 8085. The public web
address stays the same. Stop this configuration with `docker compose -f compose.yaml -f compose.replicas.yaml down`.

</details>

## System architecture

```mermaid
flowchart TD
    Browser["Browser · HTML, CSS and JavaScript"] -->|"Pages and HTTP requests"| Nginx["NGINX · 8080"]
    Nginx -->|"/api and /games · HTTP/JSON"| Game["game-service · 8081"]
    Game <-->|"Rooms, seats and game IDs"| Matches["matches-service · 8085"]
    Game -->|"Guest identity and profile"| Players["player-service · 8082"]
    Game -->|"Registration"| Register["register-service · 8083"]
    Game -->|"Account sessions"| Auth["authentication-service · 8084"]
    Game -->|"UCI"| Engine["Stockfish 19"]
    Game --> RoomsDB[("rooms.sqlite")]
    Matches --> MatchesDB[("matches.sqlite")]
    Players --> PlayersDB[("players.sqlite")]
    Register --> AccountsDB[("accounts.sqlite")]
    Auth --> AccountsDB
```

The diagram follows browser requests. [NGINX](infrastructure/nginx/default.conf.template) serves the
interface and proxies the two API prefixes. The services exchange HTTP requests with JSON bodies.
Registration also resolves player identities, and both registration and player profiles verify account
sessions with authentication.

In the default deployment, Compose supplies service addresses and registers all five Java services
in Consul. Consul checks `GET /health` every five seconds. A `204` means the HTTP process responds.
The [discovery module](consul-discovery) handles registration from Java in the replica deployment.

### How a room becomes a saved game

1. **Create.** The browser sends the encounter name, a room code and an operation key. Game-service
   verifies the session. Matches-service reserves the code and asks game-service to create a game by UUID.
2. **Join.** Matches-service reserves Black for the joining player. Game-service records the seat ID.
   Matches-service confirms the participant and name in its catalog.
3. **Move.** Game-service checks the seat IDs against the catalog and applies the move. SQLite commits
   the new history only if the previous position and seat assignments still match.
4. **Review.** Matches-service lists catalog entries for the signed-in player or guest. Selecting one
   loads the board and moves from game-service by room code.

## Hexagonal architecture

### Backend

The shared [chess-core model](chess-core/src/main/java/software/ulpgc/chess/application/domain/model)
defines the rules. Each service has its own `application` and `infrastructure` packages.
[Main](game-service/src/main/java/software/ulpgc/chess/gameservice/Main.java) constructs the adapters and injects them into the use cases.

| Role in a move | Classes and responsibility |
| --- | --- |
| HTTP input | `GameHttpServer` registers the route. [GameApiHandler](game-service/src/main/java/software/ulpgc/chess/gameservice/infrastructure/adapters/web/GameApiHandler.java) verifies the browser session and resolves the room. |
| Transport | `HttpRequests` checks the media type and byte limit. `RoomJsonCodec` maps JSON to values and serializes responses. |
| Application entry point | [MoveUseCase.execute](game-service/src/main/java/software/ulpgc/chess/gameservice/application/usecases/MoveUseCase.java) receives the expected game, player ID and move. |
| Domain | `GameWithSeats` checks the actor. `Game` and `State` apply the rules and build the next position and history. |
| Output port | [GameHistoryWriter](game-service/src/main/java/software/ulpgc/chess/gameservice/application/ports/GameHistoryWriter.java) defines the conditional save operation. |
| Persistence adapter | `SqliteRoomRepository` controls the transaction. `SqliteGameStore` maps seats and ordered moves to SQL. |

### Service modules and main classes

| Module | Use cases | Ports and adapters |
| --- | --- | --- |
| [game-service](game-service) | `GetRoomUseCase`, `EnterRoomUseCase`, `StockfishDuelUseCases` | `MatchCatalogReader` via `HttpMatchesService`, `RoomRepository` via SQLite or memory, `ChessEngine` via `StockfishEngine` |
| [matches-service](matches-service) | `CreateMatchUseCase`, `EnterMatchUseCase`, `GetMatchUseCase`, `ListPlayerMatchesUseCase` | `HttpGameCommands` and `HttpGameReader` call the game API. `SqliteMatchCreationStore` and `SqliteMatchCatalog` store reservations and matches. |
| [player-service](player-service) | `ResolvePlayerUseCase`, `RenamePlayerUseCase` | `PlayerRepository` via `SqlitePlayerRepository` or `InMemoryPlayerRepository` |
| [register-service](register-service) | `AccountUseCases` | `AccountRepository` via `SqliteAccountRepository`, `PasswordHasher` via `Argon2PasswordHasher` |
| [authentication-service](authentication-service) | `AuthenticationUseCases` | `SqliteSessionRepository` stores session fingerprints and expiry data. |

### Frontend

[main.js](chess-frontend/src/main/resources/web/main.js) passes `RoomApi` and the tab's session storage to `RoomActions`,
then hands the actions to `startApp`.

| Role | Implementation |
| --- | --- |
| UI and input adapter | [index.html](chess-frontend/src/main/resources/web/index.html), CSS and SVG display the board. [app.js](chess-frontend/src/main/resources/web/app.js) handles clicks, promotion choices and rendering. |
| Interaction use cases | [RoomActions](chess-frontend/src/main/resources/web/room-actions.js) coordinates creation, joining, moves, retries, history and synchronization. |
| Service port | The object passed to `RoomActions` supplies methods such as `state()`, `action()` and `loadMatchHistory()`. JavaScript expresses the contract through the methods the caller uses. |
| HTTP adapter | [RoomApi](chess-frontend/src/main/resources/web/room-api.js) calls `fetch`, supplies the current CSRF token and converts responses into browser data. |

The [creation retry tests](chess-frontend/src/test/javascript/creation-retry.test.mjs) pass a service double
to `RoomActions` to simulate lost replies and changed players. The interaction logic runs independently
of both the DOM and a live backend.

## HTTP contract

The browser uses the same origin as the page. Start with `GET /api/session` and `GET /api/state`.
Keep the browser cookies and send the current CSRF `token` with each write. The server derives the
acting player from the session. JSON request bodies use `Content-Type: application/json` and a limit
of 8,192 bytes.

### Rooms and games

In public `/games/{id}` URLs, `{id}` is the **room code**. The `id` in a coordinated game's response
is its **game UUID**. Anyone who knows a room code can read that game. Moving requires a seat and the
correct turn.

| Method and path | Request fields | Successful result |
| --- | --- | --- |
| `GET /api/state` | Browser cookies | `200` with viewer, selected room, pieces, presence and token |
| `POST /games` | `name`, `token`, `operationKey` and `code` for retryable creation | `201` with the game and a `Location` header |
| `POST /api/rooms/participants` | `code`, `name`, `token` | `200` with the joined or reopened room |
| `DELETE /api/rooms/view` | `token` | `200` with `room: null`. The seat stays assigned. |
| `GET /games/{id}` | Room code in path | `200` with `id`, `room` and `pieces` |
| `PUT /games/{id}` | `from`, `to`, `token` and optional `promotion` | `200` with the updated position and move list |
| `GET /api/matches` | Active session | `200` with this player's recorded matches, newest first |
| `PUT /api/stockfish/games/{code}` | `name`, `token` | `201` with a new or reopened duel |

Room codes accept 1–30 letters, digits, hyphens or underscores and are normalized to uppercase.
Operation keys are case-sensitive, must contain 1–128 characters and cannot be blank. Omitting the key creates a separate local
room on each request. The browser always sends a key for multiplayer games.

**Example requests.** Replace the token in each example with the current value for that browser.
Create a room as Alice with `POST /games`.

```json
{ "name": "Alice", "code": "ABC123", "operationKey": "alice-game-01", "token": "<alice-token>" }
```

Join from Bob's browser with `POST /api/rooms/participants`.

```json
{ "name": "Bob", "code": "ABC123", "token": "<bob-token>" }
```

Play White's first move with `PUT /games/ABC123`.

```json
{ "from": "e2", "to": "e4", "token": "<alice-token>" }
```

The response should contain `pieces.e4` equal to `WhitePawn`, `room.turn` equal to `Black` and one
entry in `room.moves`. A promotion accepts `queen`, `rook`, `bishop` or `knight`.

### Errors and recovery

For example, try `e2 → e5` as White before either player has moved in a full room.
The API returns `400` with the following body. White keeps the turn and the move list stays empty.

```json
{ "message": "Invalid movement for this piece", "token": null }
```

| Status | Meaning | Recovery |
| --- | --- | --- |
| `400` | Invalid fields, illegal move or full room | Correct the input or check the board and seats. |
| `401` / `403` | Missing or expired access / invalid form token | Check the session, sign in if required and reload state. |
| `404` / `405` | Unknown room or route / unsupported method | Check the code, path and `Allow` header. |
| `409` | Conflicting creation or a position changed before saving | Reload before deciding whether to submit another move. |
| `413` / `415` | Body exceeds the limit / unsupported content type | Send a smaller JSON body with the correct header. |
| `503` | A required service, database or engine is unavailable | Restore availability and read the current state before retrying. |

<details>
<summary>Profile and account routes</summary>

| Method and path | Input in addition to the token on writes | Result |
| --- | --- | --- |
| `GET /api/profile` | Active session | `200` with profile and token |
| `PUT /api/profile` | `name`, trimmed to 1–40 characters | `200` with updated profile and token |
| `GET /api/session` | Browser cookies | `200` with account status, viewer and CSRF token |
| `POST /api/accounts` | `username`, `password` | `201` with sign-in required |
| `POST /api/session` | `username`, `password` | `201` with the authenticated session view |
| `DELETE /api/session` | Current session | `200` with a new guest identity |
| `DELETE /api/accounts/current` | `password` | `200` after deactivation |

Account sessions expire after eight hours or 30 minutes of inactivity. The browser holds the account
credential in an HttpOnly cookie. Account writes check the origin when supplied. Registration stores
a salted Argon2id hash. Authentication checks the account is active and records a digest of its session token.

</details>

<details>
<summary>Service-to-service contracts</summary>

NGINX exposes the public API above. The following calls use service origins inside the Compose network.

| Destination | Operations |
| --- | --- |
| Matches | `POST /internal/matches` reserves a room. `POST /internal/matches/participants` coordinates entry. `GET /internal/match-catalog/{code}` and `GET /internal/players/{playerId}/matches` read the catalog. |
| Games | `PUT /internal/games/{gameId}` creates by UUID. `GET /internal/games/{gameId}` reads the seats and moves. `PUT /internal/games/{gameId}/black` confirms Black. Local room operations use `POST /internal/rooms` and `POST /internal/rooms/participants`. |
| Players | `POST /players/resolve` and `PUT /players/name` manage guest profiles. `GET` and `PUT /players/current` use an account session. |
| Registration | `POST /accounts`, `GET /accounts/by-player/{playerId}` and `DELETE /accounts/current` manage account status. |
| Authentication | `POST /sessions` issues a session. `GET` and `DELETE /sessions/current` validate and revoke it. |

Game-service sends `REGALIA_GAME_GATEWAY_TOKEN` to matches-service. Matches-service uses the separate
`REGALIA_MATCHES_TOKEN` for calls back to game-service. Both use bearer authentication.
Each value must contain 32–128 URL-safe letters, digits, hyphens or underscores.

</details>

## Data model and persistence

| Model | What it represents |
| --- | --- |
| `User` | A stable player ID and a display name. An account can be linked to that ID. |
| `Room` | A shared code, White, optional Black and a game. The server assembles this view from the catalog and game data for coordinated rooms. |
| `RecordedMatch` | The code, game ID, creation time and names recorded when the players joined. |
| `GameWithSeats` | A game plus the player IDs allowed to play White and Black. |
| `Game` and `State` | A game ID, ordered moves, board, side to move, castling rights and en passant target. |
| `Board` and `Move` | A mapping from squares to pieces, and a move's origin, destination and optional promotion. |

### Where the data lives

Each service initializes its schema at startup. The following paths refer to the owning container.

| Volume | SQLite file | Stored data and schema |
| --- | --- | --- |
| `matches-data` | `/data/matches.sqlite` | [Creation reservations](matches-service/src/main/resources/match-schema.sql), [room catalog and Black reservations](matches-service/src/main/resources/match-catalog-schema.sql) |
| `rooms-data` | `/data/rooms.sqlite` | [Games, seat IDs, moves, local rooms, duels and browser sessions](game-service/src/main/resources/schema.sql) |
| `players-data` | `/data/players.sqlite` | [Player IDs and public profile names](player-service/src/main/resources/player-schema.sql) |
| `accounts-data` | `/data/accounts.sqlite` | Registration writes [accounts and password hashes](register-service/src/main/resources/account-schema.sql). Authentication writes [session records](authentication-service/src/main/resources/authentication-schema.sql). |

**Trace a saved game.** Open `http://127.0.0.1:8080/games/ABC123` after replacing `ABC123`
with a code from **History**. The response includes the position, the turn and the ordered moves.

<details>
<summary>Follow a room code from the match catalog to the saved moves in SQLite</summary>

In `matches.sqlite`, find the game UUID and the recorded players.

```sql
SELECT game_id, white_name, black_name, created_at
FROM match_catalog
WHERE code = 'ABC123'
```

In `rooms.sqlite`, substitute the returned UUID to read the moves in play order.

```sql
SELECT ply, origin, destination, promotion
FROM game_moves
WHERE game_id = '<game-uuid>'
ORDER BY ply
```

</details>

`Game.replay` reconstructs the position by applying those moves in order. The repository checks
the stored seats and previous history inside a write transaction. If two requests try to move from
the same position, the second writer sees the updated game and receives `409`.

With `REGALIA_BROWSER_SESSION_KEY` set, game-service persists the selected room and CSRF challenge,
stores a fingerprint of the browser cookie and encrypts any stored account token with AES-GCM.
Without the key, browser sessions live in memory. Games still persist in SQLite. Retaining a seat
as a guest depends on retaining the browser identity.

## Design contribution

**Recover a room after a lost response.** A player can lose the connection just after the server saves
a room. Starting over could give the player a second code while their opponent waits in the first room.

`RoomActions` saves the pending creation in the tab's `sessionStorage` before sending it. **Retry creating room**
reuses the same player, name, code and operation key with the current CSRF token. The server can return
the same game, including moves already made. A different player cannot replay the pending request.

Matches-service keeps an unconfirmed reservation across restarts. A definitive creation conflict releases
the pending code. A lost response leaves the original request available for retry. Closing the tab ends
the tab's retry storage. The saved game can still be found through **History** once confirmed.

**Return to a game under a new profile name.** A seat belongs to a player ID. A player can change their
public name and resume the same game while the history still shows the original participants.
Opening another saved game for review also preserves the active board.

## Screenshots

**Ezequiel1** played White and **Ezequiel2** played Black in room `84A4FF`. These captures predate SQLite
storage. The [restart check](#manual-verification-with-two-browsers) covers persistence in the current deployment.

### Board with both players

![White and Black connected to the same board](docs/screenshots/board.png)

### Shared room code

![Room panel showing code 84A4FF](docs/screenshots/room.png)

### Recorded moves

![Move history for room 84A4FF after eight moves](docs/screenshots/history.png)

## Verification

Run the following commands from the repository root. Each suite has its own prerequisites.

| Check | Command | Coverage |
| --- | --- | --- |
| Java with JDK 27 and Maven | `mvn test` | Domain rules, HTTP contracts, service integration, SQLite and recovery |
| Browser logic with Node.js 24 | `node --test chess-frontend/src/test/javascript/*.test.mjs` | Accounts, profiles, creation retries, history and room entry |
| Full deployment with Docker running | `mvn "-Dregalia.docker.tests=true" test` | NGINX, Consul, replicas, Stockfish, account access and container recreation |

The default local run passed **284 Java tests** and **27 JavaScript tests**. Maven also discovered
11 opt-in Docker checks and one check that requires a local Stockfish executable.

- [RoomRepositoryContractTest](game-service/src/test/java/software/ulpgc/chess/gameservice/RoomRepositoryContractTest.java)
  runs the same workflow with in-memory and SQLite adapters.
- [GameHttpIntegrationTest](game-service/src/test/java/software/ulpgc/chess/gameservice/GameHttpIntegrationTest.java)
  exercises rejected moves and substitutes a test engine to verify recovery after a failed turn.
- [DockerDeploymentIntegrationTest](chess-frontend/src/test/java/software/ulpgc/chess/frontend/DockerDeploymentIntegrationTest.java)
  builds an isolated Compose project on a free port, checks service failures and restarts, then removes its
  test containers and volumes. Logs are written to `chess-frontend/target/docker-check-*`.

<details>
<summary>Check a local Stockfish executable</summary>

Set `REGALIA_STOCKFISH_PATH` to the executable on your machine, then run the adapter test.

```powershell
mvn -pl game-service -am '-Dtest=StockfishEngineTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

The Docker game image includes Stockfish 19 for Linux AMD64 and ARM64. The adapter sends the recorded
moves over UCI and applies the engine's reply through the same domain rules as a human move.
If the search fails, the API returns `503` and the last confirmed board and move list stay available.

</details>

### Manual verification with two browsers

Start with steps 1 and 2 of the [two-player walkthrough](#two-players-on-one-computer) and keep both windows open.
In the browser's **Network** panel, inspect `POST /games`, `POST /api/rooms/participants` and
`PUT /games/{id}` to see the JSON exchanged with the backend.

| Check | Action | Expected result |
| --- | --- | --- |
| Invalid move | Before the first legal move, try `e2 → e5`. | HTTP `400`. White still moves first and the list is empty. |
| Synchronization | Play `e2 → e4`, `e7 → e5`, `g1 → f3`. | Both boards agree and Black has the next turn. |
| History | Open **History** and select the room. | The original names, saved position and three moves are visible. |
| Disconnection | Set one window offline for over 15 seconds, then reconnect. | The other player sees a notice. Both seats and the turn survive. |
| Restart | Run `docker compose restart game-service matches-service`. Wait for startup and refresh both windows. | Reopen the code if needed. The three moves remain and Black can play `b8 → c6`. |
| Profile change | Save a different profile name and inspect the same game again. | The profile changes and the recorded participant names stay the same. |
