<h1 align="center">Chess Software · Regalia</h1>

<p align="center">
  <strong>Multiplayer chess in the browser</strong><br>
  Create a room, play a friend, and revisit your saved games.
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
  <a href="#run-the-docker-compose-deployment">Quick start</a> ·
  <a href="#communication-contract">HTTP contract</a> ·
  <a href="#required-screenshots">Screenshots</a> ·
  <a href="#verification">Tests</a>
</p>

## Table of contents

|   | Section |   | Section |
| :---: | --- | :---: | --- |
| 1 | [Delivery objective](#delivery-objective) | 6 | [Data model and connecting users](#data-model-and-connecting-users) |
| 2 | [Dependencies, build and execution](#dependencies-build-and-execution) | 7 | [Match history](#read-only-match-queries) |
| 3 | [Delivery structure and main classes](#delivery-structure-and-main-classes) | 8 | [Incorporated idea](#incorporated-idea) |
| 4 | [System architecture](#system-architecture) | 9 | [Required screenshots](#required-screenshots) |
| 5 | [Communication contract](#communication-contract) | 10 | [Verification](#verification) |

## Delivery objective

Build a chess application where two users connect through a shared room code, play alternating moves and consult their game history. The current delivery provides a browser interface, a Java backend, JSON communication and SQLite storage.

## Dependencies, build and execution

| Dependency | Version or use |
| --- | --- |
| JDK | 27 |
| Maven | 3.10.0 in the Docker build image |
| Gson | 2.14.0, backend JSON serialization |
| Javalin | 7.2.4, HTTP servers |
| SLF4J Simple | 2.0.20, server logging |
| SQLite JDBC | 3.54.1.0, room, match, player and account storage |
| Password4j | 1.8.4, Argon2id password hashing in registration and verification in authentication |
| JUnit Jupiter | 5.11.4, automated tests only |
| Node.js | 24.20.0 used to run the optional frontend tests |
| NGINX | 1.30.6-alpine, serves the frontend and forwards HTTP requests |
| Consul | 1.22.7, registers the Java services and checks their HTTP availability |
| Docker Compose | 5.6.0 used to validate the deployment configuration |

From the repository root:

```bash
mvn compile
```

In IntelliJ, open the root `pom.xml`, select JDK 27 and reload Maven. The Java entry points are the `Main` classes in player-service, register-service, authentication-service, game-service and matches-service. Use the repository root as their working directory. Compose starts all five services with NGINX and is the recommended browser setup.

For direct Java API development, start player-service, then register-service to initialize the account database, then authentication-service and game-service. The player and registration HTTP clients connect lazily, so their startup does not call back into authentication. Direct Java entry points default to loopback.

The default direct ports are 8082 for players, 8083 for registration, 8084 for authentication and 8081 for games. Player and game databases remain `.regalia/players.sqlite` and `.regalia/rooms.sqlite`; registration and authentication share `.regalia/accounts.sqlite`. Existing positional arguments retain their meaning. Player-service optionally accepts the authentication origin as its fourth argument, register-service as its fifth, and game-service accepts registration and authentication origins as its fifth and sixth arguments. Their defaults are `http://127.0.0.1:8083` and `http://127.0.0.1:8084` where applicable. These direct API runs do not host browser assets.

### Run the Docker Compose deployment

With Docker running in Linux-container mode and port 8080 available, run these commands from the repository root. The Java services are built inside Docker; this path does not require Java or Maven on the host:

Generate two service credentials in the same PowerShell window where you run Compose. Keep these values
private and use the same window for subsequent Compose commands.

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

Keep the same `REGALIA_BROWSER_SESSION_KEY` when recreating the game-service container. When set,
game-service stores browser sessions in its SQLite database, including the selected room and CSRF
challenge. SQLite stores only a fingerprint of the browser cookie and an AES-GCM encrypted account
token. The key stays in the deployment environment. Without the optional key, game-service uses
in-memory sessions.

Open [Regalia through NGINX](http://127.0.0.1:8080) after the services finish starting. NGINX serves the frontend directly from its source directory and forwards `/api`, `/api/...`, `/games` and `/games/...` to `http://game-service:8081`. The game service calls `http://player-service:8082`. The internal player-service endpoints are not routed. Java remains responsible for sessions, profiles, rules and storage.

`compose.yaml` defines NGINX, Consul and the five Java services. The shared Dockerfile builds the Java services with Maven and JDK 27 and packages each in its own Java 27 runtime target. Container images remain pinned by digest. `.dockerignore` includes the required POMs and service sources. NGINX serves the frontend from a read-only mount.

Only NGINX publishes a host port, bound to `127.0.0.1`. The five Java services listen on `0.0.0.0` inside their containers and use Compose DNS. NGINX forwards `/api` and `/games` to game-service. Browser requests use those prefixes. The creation calls between game-service and matches-service use their private origins.

Consul runs in development mode for this local deployment. [Compose](compose.yaml) provides the JSON
configuration that registers one instance of each Java service and checks `GET /health` every five seconds. Each route returns
`204` when its HTTP server responds. These checks cover process availability. To see the current check
results, query the Consul API from inside its container:

```powershell
docker compose exec -T consul wget -qO- http://127.0.0.1:8500/v1/agent/checks
```

### Register replicas in Consul

Use the [replica configuration](compose.replicas.yaml) to run two instances each of game-service
and matches-service. Instances in each group share that service's SQLite volume and the game instances
use the same `REGALIA_BROWSER_SESSION_KEY` from the setup above. Each Java instance registers itself
with Consul after its HTTP server starts. `REGALIA_CONSUL_URL` points to the internal Consul API.
`REGALIA_CONSUL_INSTANCE` is the instance's unique Docker hostname and registration ID.
If Consul loses the registration during a restart, the running services register themselves again.
The replica configuration sets the Consul agent's network options in the startup command and
uses `CONSUL_LOCAL_CONFIG` to limit DNS results to passing instances. Consul's API and DNS stay
within the Compose network. NGINX discovers healthy instances through Consul DNS and uses them for
browser game requests and calls between the two Java services. Its listeners on ports 8081 and 8085
are internal to the Compose network. The browser still uses port 8080.

```powershell
docker compose -f compose.yaml -f compose.replicas.yaml up --build -d
docker compose -f compose.yaml -f compose.replicas.yaml exec -T nginx nginx -t
docker compose -f compose.yaml -f compose.replicas.yaml exec -T consul wget -qO- "http://127.0.0.1:8500/v1/health/service/game-service?passing"
docker compose -f compose.yaml -f compose.replicas.yaml exec -T consul wget -qO- "http://127.0.0.1:8500/v1/health/service/matches-service?passing"
```

| Volume | File in its owning container |
| --- | --- |
| `players-data` | `/data/players.sqlite`, written only by `player-service` |
| `rooms-data` | `/data/rooms.sqlite`, written only by game-service |
| `matches-data` | `/data/matches.sqlite`, written only by matches-service |
| `accounts-data` | `/data/accounts.sqlite`, shared by registration and authentication with separate table ownership |

Docker volumes and direct Java `.regalia` files store separate deployments. All Java containers use the same non-root UID, allowing the two account services to access their shared volume. Registration creates the account schema; authentication starts after it and uses `restart: on-failure` if schema initialization has not finished. This is startup recovery, not a health check. Volumes preserve profiles, games, accounts and session digests across container recreation.

For a web entry point on port 8090, set this variable in PowerShell before starting Compose:

```powershell
$env:REGALIA_PORT = '8090'
docker compose up --build -d
```

Inspect or stop the deployment with:

```bash
docker compose ps
docker compose logs
docker compose down
```

`docker compose down` stops the containers while retaining their data volumes. The direct Java entry points default to `127.0.0.1`; the player-service third argument and game-service fourth argument optionally select another bind address. NGINX owns frontend hosting and HTTP forwarding; there is no separate Java gateway module.

## Delivery structure and main classes

```text
./
├── pom.xml
├── README.md
├── Dockerfile
├── compose.yaml
├── infrastructure/nginx/default.conf.template
├── chess-core/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/
│       │   ├── application/domain/model/
│       │   ├── application/ports/
│       │   └── infrastructure/adapters/
│       └── test/java/software/ulpgc/chess/application/domain/model/
├── player-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/playerservice/
│       │   ├── Main.java
│       │   ├── application/ports/
│       │   ├── application/usecases/
│       │   └── infrastructure/adapters/
│       ├── main/resources/player-schema.sql
│       └── test/java/software/ulpgc/chess/playerservice/
├── game-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/gameservice/
│       │   ├── Main.java
│       │   ├── application/ports/
│       │   ├── application/usecases/
│       │   ├── infrastructure/adapters/
│       │   └── infrastructure/http/
│       ├── main/resources/schema.sql
│       └── test/java/software/ulpgc/chess/gameservice/
├── register-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/registerservice/
│       │   ├── Main.java
│       │   ├── application/domain/model/
│       │   ├── application/ports/
│       │   ├── application/usecases/
│       │   └── infrastructure/adapters/
│       ├── main/resources/account-schema.sql
│       └── test/java/software/ulpgc/chess/registerservice/
├── authentication-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/authenticationservice/
│       │   ├── Main.java
│       │   ├── application/domain/model/
│       │   ├── application/ports/
│       │   ├── application/usecases/
│       │   └── infrastructure/adapters/
│       ├── main/resources/authentication-schema.sql
│       └── test/java/software/ulpgc/chess/authenticationservice/
├── matches-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/software/ulpgc/chess/matchesservice/
│       │   ├── Main.java
│       │   ├── application/ports/GameReader.java
│       │   ├── application/usecases/GetMatchUseCase.java
│       │   └── infrastructure/adapters/
│       └── test/java/software/ulpgc/chess/matchesservice/
├── consul-discovery/
│   ├── pom.xml
│   └── src/main/java/software/ulpgc/chess/consuldiscovery/ConsulRegistration.java
├── chess-frontend/
│   ├── pom.xml
│   └── src/
│       ├── main/resources/web/
│       │   ├── index.html
│       │   ├── style.css
│       │   ├── main.js
│       │   ├── app.js
│       │   ├── room-actions.js
│       │   ├── room-api.js
│       │   └── assets/
│       ├── test/java/software/ulpgc/chess/frontend/
│       └── test/javascript/
└── docs/screenshots/
```

`chess-core` defines the chess rules and data model and supports loading board positions from FEN. `player-service` resolves stable guest-player identities and stores public names in its own SQLite database. `game-service` executes room and game operations, manages sessions and stores matches. `chess-frontend` contains the board presentation, browser interactions and deployment checks. NGINX serves these assets and forwards public API requests to the game service.

`register-service` owns account metadata, password hashes and account status. `authentication-service` reads those records and owns authenticated sessions in the same account file. Both are included in Compose and are called by game-service through HTTP ports. The browser-facing backend and Account tab support registration, sign-in, sign-out and deactivation.

## System architecture

```mermaid
flowchart LR
    F["Frontend in browser"] -->|"HTTP"| W["NGINX in Docker: port 8080"]
    W -->|"HTTP proxy"| G["Game service: port 8081"]
    G -->|"Verified browser creation via HTTP"| M["Matches service: port 8085"]
    M -->|"Create once and read via HTTP"| G
    M -->|"Creation reservations via JDBC"| MD["Matches SQLite database"]
    G -->|"PlayerIdentity via HTTP/JSON"| P["Player service: port 8082"]
    G -->|"RoomRepository via JDBC"| D["Rooms SQLite database"]
    P -->|"PlayerRepository via JDBC"| PD["Players SQLite database"]
    G -->|"AccountRegistration via HTTP"| R["Register service: port 8083"]
    G -->|"AccountAuthentication via HTTP"| A["Authentication service: port 8084"]
    R -->|"Resolve guest identity"| P
    R -->|"Verify account token"| A
    P -->|"Verify account profile token"| A
    R -->|"Account metadata and hashes"| AD["Shared accounts SQLite database"]
    A -->|"Read accounts and write sessions"| AD
```

The browser uses one web origin served by NGINX. The game and player services run in separate Java processes using Javalin, with one container per service in Compose. When opening a session, the game service obtains its guest-player identity through the `PlayerIdentity` port and its HTTP adapter. The game service persists rooms in SQLite and can persist browser sessions in the same database. The player service persists profile identifiers and names in a separate SQLite file and volume. Browser cookies let the original players reopen a saved room after restarting the services.

Game-service verifies account sessions before protected operations and permits guest access while that player has no account. In Compose, matches-service coordinates keyed creation and room entry. For cataloged matches it decides who takes Black and records the confirmed assignment. Game-service stores the assignments needed for move validation and the ordered moves.

### Planned service boundaries

This table records the target responsibility split. The five Java services run in Compose. Matches-service reserves the code and game UUID and owns the confirmed catalog entry for keyed requests. Game-service uses the catalog and the saved game by UUID for creation responses, entry responses and moves in coordinated rooms. The local room transaction still applies seat assignments during the storage migration.

| Component | Responsibility and data ownership |
| --- | --- |
| `player-service` | Stable player identifiers and public display names |
| `game-service` | Authoritative chess state, move validation, ordered move history and game result |
| `matches-service` | Room codes, White and Black seats, participant records, creation date and associated game identifier; lists matches and obtains their state and moves from `game-service` |
| `register-service` | Account creation and deactivation, account status and the association with a stable player identifier |
| `authentication-service` | Reads active accounts and password hashes and owns authenticated session rows in the shared account database |
| Frontend | Board presentation and user interaction through the service contracts |
| NGINX | Serves frontend files and routes HTTP requests to the services |

A participant record preserves the player identifier and display name used in that match. Account deactivation must end access while preserving recorded matches and moves. A display-name change must not rewrite the names recorded in earlier matches. Services identify the acting user from a verified session, rather than trusting a player identifier supplied by the frontend.

Services communicate through HTTP and JSON using application ports and infrastructure adapters. Each service controls writes to its own data; registration and authentication share the account file but write different tables. Until room and game storage have been separated with failure handling in place, the existing room-and-move transaction stays in `game-service`. NGINX handles HTTP forwarding and frontend hosting. Direct API checks belong to their Java service modules; frontend files and gateway behavior are checked through the Docker deployment tests in `chess-frontend`.

### Backend hexagonal architecture

| Role | Concrete packages and classes |
| --- | --- |
| Domain | `chess-core`: `application/domain/model`, including `Room`, `Game`, `State`, `Board`, `User` and `Move` |
| Use cases | `game-service/application/usecases`: `CreateRoomUseCase`, `GetRoomUseCase`, `JoinRoomUseCase`, `EnterRoomUseCase`, `MoveUseCase` |
| Storage port | `game-service/application/ports/RoomRepository` |
| Player identity port | `game-service/application/ports/PlayerIdentity`, implemented by `infrastructure/adapters/HttpPlayerService` |
| Player profile updates | `game-service/application/ports/PlayerProfileUpdater`, implemented by the same `HttpPlayerService` adapter; `PlayerProfileUseCases` validates names and preserves identity |
| Storage adapter | `infrastructure/adapters/SqliteRoomRepository` coordinates room metadata and the transaction. Its package-private `SqliteGameStore` registers games, tracks player assignments and reads and writes ordered moves. `SqliteDatabase` initializes storage and configures connections. Tests can use `InMemoryRoomRepository` |
| Incoming HTTP adapters | `infrastructure/adapters/RoomApiHandler`, `GameApiHandler` and `PlayerProfileApiHandler`, registered by `GameHttpServer` |
| Transport support | `infrastructure/http`: `RoomJsonCodec`, `ApiMessages`, `HttpResponses` |
| Sessions | `infrastructure/adapters/BrowserSessions` |
| Player service | `player-service/application/usecases/ResolvePlayerUseCase` and `RenamePlayerUseCase`, exposed by `infrastructure/adapters/PlayerApiHandler` and `PlayerHttpServer` |
| Player storage | `player-service/application/ports/PlayerRepository`, implemented by `infrastructure/adapters/SqlitePlayerRepository` with `SqlitePlayerDatabase`. Tests can use `InMemoryPlayerRepository` |
| Web entry point | NGINX uses `infrastructure/nginx/default.conf.template` for HTTP forwarding and frontend resources |

Game-service package paths are relative to `software/ulpgc/chess/gameservice`. Its `Main` connects the collaborators through constructors. Storage-facing use cases depend on `RoomRepository`, while `EnterRoomUseCase` composes lookup and joining. Domain rules do not depend on HTTP, JSON or storage implementations.

Room coordination and chess operations remain separate use cases. Within SQLite, `SqliteRoomRepository` handles room identifiers, participant snapshots and the game reference. `SqliteGameStore` registers games using their IDs and assigned player IDs and manages move order, promotion values and replay. The store uses the repository's connection so a failure when creating a room or registering its game rolls back both writes.

`GameHttpServer` declares the Javalin routes, including `get("/games/{id}", ...)` and `post("/games", ...)`. Its handlers adapt the Javalin `Context` to the existing use cases. Room operations execute one at a time to preserve consistent updates. This follows the framework used in the classroom example.

### Read-only match queries

`matches-service` is a separate Java application for querying a recorded encounter by room code. Its
`GetMatchUseCase` reads the catalog through `MatchCatalogReader` and the current game through `GameReader`.
`HttpGameReader` uses the catalog's game UUID to call `GET /internal/games/{gameId}` when the
coordinator credential is configured. Game-service reads the ordered moves and assigned player IDs
of a new game by UUID. Older games use their stored room assignments. The internal response carries those values, which the
reader reconstructs into the shared `GameWithSeats` model with `Game.replay()`. The catalog supplies the
display names and creation time. The reader uses `GET /games/{code}` for rooms without a catalog entry,
historical non-UUID identifiers or direct runs without the credential. Both paths are read-only.
The internal route uses the `REGALIA_MATCHES_TOKEN` bearer credential. It returns `401` for invalid
credentials, `400` for invalid UUIDs and `404` if the game UUID is absent.

The private `GET /internal/match-catalog/{code}` on matches-service accepts a canonical uppercase
room code and the `REGALIA_GAME_GATEWAY_TOKEN` bearer credential. It returns the recorded room code,
game ID, creation time and participants directly from the catalog, including while game-service is
offline. A code missing from the catalog returns `404`. Storage failures return `503`.
When `GET /games/{id}` has no local room for the code, game-service can use this catalog route
and load the board and history from its own game storage by UUID. The response includes the recorded
participant names. An unavailable catalog or game, or conflicting assignments, return `503`.
A room found locally remains readable while matches-service is offline.

Run `software.ulpgc.chess.matchesservice.Main` in IntelliJ with JDK 27. Its defaults are port `8085`, game
origin `http://127.0.0.1:8081` and bind address `127.0.0.1`. Optional arguments follow this order:
`8095 http://127.0.0.1:8091 127.0.0.1 .regalia/matches.sqlite`. The fourth argument selects the catalog
database and defaults to `.regalia/matches.sqlite`. To query games through the public NGINX address
with a direct reader, use `8085 http://127.0.0.1:8080` and leave the coordinator credential unset.
The authenticated UUID query uses the direct game-service origin.
The HTTP client and server close explicitly when the process stops.

`GET http://127.0.0.1:8085/matches/ABC123` returns `code`, `gameId`, `createdAt`, historical `white`
and `black`, `turn`, `inCheck`, `winner`, `stalemate` and `moveCount`. The catalog supplies the room code,
historical participants and original creation time in UTC. Game-service supplies the current game state
and the ordered moves used to calculate the summary. Rooms absent from the catalog are still available
from game-service with `createdAt: null`. A waiting match has a null Black participant and no moves.
The room code is normalized as for joining a room. Use the room code in the public `/games/{code}` URL
and the game UUID in the private `/internal/games/{gameId}` URL.

A missing encounter returns `404`; invalid codes return `400`; unsupported writes return `405` with
`Allow: GET`. An unavailable catalog or game service, invalid data, a missing or different game, or
participant identifiers that differ between services returns `503`. A seat can be temporarily out
of sync while room entry is being recorded. The HTTP response limit is 1 MiB, with a two-second connection
timeout and a four-second request timeout covering the complete response. Queries return JSON and `Cache-Control: no-store`
and issue no session cookies. They retain the current policy permitting reads to anyone who knows the code;
no browser cookie or account credential is forwarded to the game source.

In Compose, matches-service is reached through its internal origin. The browser uses
`POST /games` for creation and `POST /api/rooms/participants` for room entry.

`GET /internal/players/{playerId}/matches` lists catalog entries where that exact identifier is
recorded as White or Black. Each entry contains the room code, game identifier, original UTC creation
time and recorded participants. The list is ordered from newest to oldest, using room code to break
ties, and returns an empty array when the player has no catalog entries. It reads only SQLite and
works while game-service is offline.
The route requires the gateway bearer configured in `REGALIA_GAME_GATEWAY_TOKEN` and is reachable
only through the direct matches-service origin.

`GET /api/matches` returns the same list for the current browser session through game-service.
Initialize the session with `GET /api/session` or `GET /api/state` first. The gateway derives the
player identifier from the verified session and ignores client-supplied player identifiers. It checks
that the session still belongs to the same player before returning the list. An absent, expired or
revoked session returns `401`; an unavailable matches-service or invalid history response returns
`503`. The route is available when `REGALIA_MATCHES_ORIGIN` is configured, including in Compose.

In the browser, open **History** to see saved games for the current player. Select a game to see its
saved position and moves in a read-only dialog. The active room stays selected. Coordinated room
creation and entry record rooms in the catalog automatically.

Verify the game adapters and their source modules with:

```bash
mvn -pl matches-service -am test
```

Thirteen query checks cover port substitution, code normalization, missing encounters, source failures,
malformed data, distinct identifiers, promotion reconstruction, a stalled response body, waiting games,
write rejection, SQLite read-only behavior, recovery and the Main running in an independent Java process.

### Account registration and storage

`register-service/application/domain/model/Account` represents account identity, a login username, the associated player identifier and `AccountStatus`. These packages are relative to `software/ulpgc/chess/registerservice`. An account starts `Active`; `deactivate()` returns an `Inactive` value with the same identifiers and username. `application/usecases/AccountUseCases` coordinates registration and persisted deactivation through `AccountRepository`, `PlayerIdentity` and `PasswordHasher`. `Main` injects their SQLite, HTTP and Argon2 adapters. The domain and use cases contain no Javalin, Gson, JDBC or Password4j types.

The username is separate from a public display name. It uses 3 to 40 ASCII letters, digits, dots, underscores or hyphens; surrounding whitespace is removed and letters are stored in lowercase. Thus `Alice` and `alice` identify the same login name. `HttpPlayerIdentity` resolves a stable player identifier through the existing private `/players/resolve` operation using the guest bearer credential. It validates that credential's canonical UUID format and the service response. Request fields named `id`, `playerId` or `status` do not select an account or player. Registration never copies a profile or rewrites a historical room participant.

`AccountRepository` inserts an account together with its encoded password hash, queries accounts and hashes, and deactivates an active account. `SqliteAccountRepository` uses prepared statements and one transaction for both registration writes. A credential-write failure rolls back the account insert. Account identifiers, normalized usernames and player associations are unique, including for inactive accounts. The database rejects concurrent duplicates even when both preliminary lookups found no account. Insertion does not replace a stored account, change its association or reactivate it. Missing matches return `Optional.empty()`; database failures and invalid stored values remain errors with their causes.

`Argon2PasswordHasher` encapsulates Password4j 1.8.4. Registration accepts passwords of 15 to 128 Unicode code points, preserving spaces and case. Each hash uses Argon2id version 19, 19456 KiB of memory, two iterations, parallelism one, a 32-byte output and an independent 16-byte random salt. The stored encoding includes the salt and parameters needed for verification. Plaintext passwords and guest credentials are not stored or returned. This follows the [OWASP password storage guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html); the adapter uses the [Password4j library](https://github.com/Password4j/password4j).

`SqliteAccountDatabase.initializeSchema()` explicitly applies `register-service/src/main/resources/account-schema.sql` to `.regalia/accounts.sqlite` by default. Repeated initialization preserves accounts and adds `account_passwords` without changing old identifiers or statuses. That table references `accounts.id`, with foreign keys enabled for each connection. Legacy accounts without a hash remain unchanged and receive no default password; an explicit credential-enrollment process would be required to make them usable for authentication. Registration owns schema initialization, account metadata, password hashes and account status. Authentication reads these records from the same database and owns its session operations. The player reference has no cross-database foreign key and is resolved through the identity port. Existing game and player entry points never open this database.

Start the player service first, then run `software.ulpgc.chess.registerservice.Main` in IntelliJ with the repository root as its working directory. It defaults to `127.0.0.1:8083`, `.regalia/accounts.sqlite` and player origin `http://127.0.0.1:8082`. Optional arguments follow this order: `8093 .regalia/test-accounts.sqlite http://127.0.0.1:8092 127.0.0.1`. The final bind address defaults to loopback. The HTTP client and server close explicitly when the process stops.

The current registration routes are private service operations:

| Method and path | JSON fields | Successful result |
| --- | --- | --- |
| `POST /accounts` | `credential`, `username`, `password` | `201`, with generated `id`, normalized `username`, resolved `playerId` and `status: "Active"` |
| `DELETE /accounts/current` | `credential` and `password`, or `password` with an account bearer header | `200`, preserving the account and player identifiers with `status: "Inactive"` |

Both require `application/json` and accept at most 8192 bytes. Invalid input or JSON returns `400`, duplicate registration `409`, an incorrect password or unavailable active account during deactivation `401`, unsupported content `415`, an oversized body `413`, and an identity or storage failure `503`. Responses use JSON and `Cache-Control: no-store` and contain no password, hash or guest credential. Deactivation resolves the account through the credential's player and verifies its password; supplying another account identifier cannot choose the target. It retains the username, player association and password hash, and never deletes match data. Registration has no retry key: a lost acknowledgement can follow a committed account, and a repeated request then returns a conflict.

These private registration operations are not routed directly through NGINX. Game-service exposes a public adapter that obtains the guest credential from its own browser session or forwards a verified account token for deactivation. The browser never supplies either secret in JSON. The Account tab uses these public HTTP routes.

Verify the registration service and its test dependencies with:

```bash
mvn -pl register-service -am test
```

### Authentication and session lifecycle

`authentication-service` has its own `Main`, Javalin server, use cases and ports. Its production code has no Java dependency on `register-service`. `AccountCredentials` is a private read projection containing the account identifier, associated player identifier and encoded password hash; it does not duplicate the account entity or profile. `AccountCredentialsReader` exposes only the read needed for login. `PasswordVerifier` hides Password4j, `SessionRepository` controls session persistence and `SessionTokens` hides random token generation and digesting. Tests can substitute these ports and inject a clock.

Start registration first so that `.regalia/accounts.sqlite` contains `accounts` and `account_passwords`, then run `software.ulpgc.chess.authenticationservice.Main` from the repository root. It defaults to `127.0.0.1:8084` and the same account file. Optional arguments are `8094 .regalia/test-accounts.sqlite 127.0.0.1`. Authentication opens the file in SQLite `mode=rw`: a missing file or missing account schema fails startup rather than creating a second account store. It initializes only `authentication-service/src/main/resources/authentication-schema.sql`, which adds `authentication_sessions` and its indexes without rewriting existing accounts or hashes.

| Method and path | Input | Successful result |
| --- | --- | --- |
| `POST /sessions` | JSON `username` and `password` | `201` with a new `token`, `accountId`, stable `playerId` and absolute `expiresAt` |
| `GET /sessions/current` | `Authorization: Bearer <token>` | `200` with `accountId`, `playerId` and `expiresAt`; records current session activity |
| `DELETE /sessions/current` | `Authorization: Bearer <token>` | `204` with no body; revokes that session and can be repeated |

Login resolves an active account with stored credentials and verifies the exact password. Unknown users, inactive accounts, legacy accounts without a hash and wrong passwords receive the same `401` response. An unavailable account also performs a dummy Argon2id verification; this avoids skipping the expensive password operation, without promising identical response times. Supplied tokens, identifiers and expiry dates do not select or configure the resulting session. Different browsers can log in with the same account, receive independent tokens and recover the same recorded player identifier without the original guest cookie.

Tokens contain 32 bytes from `SecureRandom`, encoded as 43 canonical Base64url characters. SQLite stores only their SHA-256 digest, never the bearer token itself. This fast digest verifies a random secret; passwords continue to use Argon2id. The token is returned only by login and is accepted only in the Authorization header for session operations, not in a URL, body or cookie. Responses use `Cache-Control: no-store`, and session queries do not return tokens or password hashes. See the [OWASP session guidance](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html).

Sessions have an absolute eight-hour lifetime and expire after thirty minutes without activity. Both boundaries are checked on the server; a successful session query refreshes activity but cannot extend the absolute deadline. Session creation atomically checks that the account is still active, saves the digest and removes expired, idle or inactive sessions. A failed insert rolls back that cleanup as well. Logout removes only the selected session. Session resolution checks the current account status in the same transaction as the activity update, so deactivation blocks every outstanding token on its next validation, including after an authentication-service restart. Inactive-session rows can remain until logout or the next successful login cleanup, but cannot authorize access. A storage failure returns `503` and never reports a successful login or logout.

Private login uses the same JSON and 8192-byte limits as registration, with `400`, `415` and `413` for malformed input, unsupported content and oversized bodies. Invalid bearer tokens return `401`; unavailable storage returns `503`. The public game-service adapter now handles browser cookies and verifies these sessions for protected game and profile operations. The Account tab provides the browser controls.

Verify authentication, registration compatibility and session recovery with:

```bash
mvn -pl authentication-service -am test
```

The private `GET /accounts/by-player/{playerId}` reports only whether an association exists, including inactive accounts. Storage errors remain `503` rather than an absent association. Game-service uses `AccountRegistration`, `AccountAuthentication` and `AccountPlayerProfiles`; their HTTP adapters validate remote responses and keep bearer tokens in Authorization headers.

### Browser account adapter and permissions

The new routes are implemented by game-service and are available through the existing NGINX `/api` proxy. The Account tab uses these routes. Browser requests use cookies automatically; JSON `token` always means the CSRF token, not the authenticated bearer token.

| Method and path | Input | Result |
| --- | --- | --- |
| `GET /api/session` | Browser cookies | Browser session state, `viewer`, CSRF `token`, `authenticated` and `requiresLogin` |
| `POST /api/accounts` | JSON `username`, `password`, `token` | `201`; registers the current guest and requires an explicit login |
| `POST /api/session` | JSON `username`, `password`, `token` | `201`; issues the account cookie and rotates the browser session and CSRF token |
| `DELETE /api/session` | JSON `token` | `200`; revokes the bound account session, clears its cookie and creates a fresh guest context |
| `DELETE /api/accounts/current` | JSON `password`, `token` | `200`; deactivates the verified account and clears its browser binding |

Load `/api/session` or `/api/state` before a write to obtain the browser's CSRF token. JSON content type, string fields and the 8192-byte limit are enforced. Missing browser sessions return `401`, mismatched CSRF tokens or foreign origins return `403`, duplicate accounts return `409`, invalid JSON returns `400`, unsupported content returns `415`, oversized bodies return `413` and unavailable services return `503`. A failed login preserves the current cookies, viewer and CSRF token. A service failure during initial session lookup does not issue a new control cookie. An expired account can still load `/api/session` to obtain a challenge for explicit logout or reauthentication; this does not authorize game or profile operations.

The existing `regalia` cookie identifies the browser control session. `regalia-account` holds the authenticated token. Both are `HttpOnly`, `SameSite=Lax` and scoped to `/`; HTTPS requests also receive `Secure`. The authenticated cookie expires no later than the granted absolute lifetime. Account login, logout and deactivation rotate the control cookie and CSRF token. Neither the guest credential nor the bearer token is returned in JSON, placed in a URL or intended for JavaScript storage. The public adapter uses the [synchronizer-token approach](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html).

Every protected request validates its actor before a room, move, profile or account write. Guest access checks the original player association even after the game service restarts, so registering or deactivating an account blocks its previous guest credential. An invalid or expired account cookie never silently becomes a guest identity. Explicit logout creates a different guest identifier that has no historical seats for the former account. Public `GET /games/{id}` remains a read-only query by code, as documented previously.

Game-service retains its port-based account cases and HTTP clients. Player-service's private `GET` and `PUT /players/current` validate the bearer token through authentication before loading or updating that player's profile. Registration's bearer-authenticated deactivation does the same; its private `GET /accounts/by-player/{playerId}` is a read-only association lookup. Account identifiers or guest credentials supplied in browser JSON are not forwarded as authority. The internal `/players`, `/accounts` and `/sessions` routes remain inaccessible through NGINX.

Current-session names remain cached independently of the saved public profile. After login in another browser, `GET /api/profile` loads that profile without rewriting encounter names. Authenticated game access does not require a profile-service request on every poll. Browser-control activity is distinct from verified player activity: repeatedly loading a login challenge for an expired account cannot keep that player marked connected. With SQLite session storage enabled, each update checks its saved revision before writing. A stale copy cannot overwrite the current session. The replica configuration shares this session storage across game-service instances and routes requests through Consul discovery.

### Using accounts in the browser

Open **Account** to create an account for the current guest or sign in with an existing username and password.
Registration preserves the current player and requires an explicit sign-in. Enter the password again to sign in;
password fields are cleared after each attempt and are never saved by the application in browser storage.
The saved public name is loaded separately and can be changed in **Room** without changing names in older games.
To return from another browser, sign in and join using the saved room code; the same player keeps their original seat.

**Sign out** revokes the current account session and starts a new guest identity. Keep the room code before leaving.
**Deactivate account** requires the password and an explicit confirmation checkbox. This blocks the account in every
browser and retains recorded participants and moves. Account creation is hidden while a previous identity requires
sign-in; **Continue as a new guest** explicitly clears that binding.

A rejected session locks room, move and profile controls and retains the current board and move history on screen.
The Account tab offers reauthentication or an explicit new guest. A fresh page loads session metadata before protected
game state. **Check session** recovers after a service failure; unavailable services never silently enable guest access.
An unconfirmed account write is followed by a session query, without automatically repeating the write. If that query
also fails, account writes remain disabled until the session can be checked. Unregistered guests can still play normally.

### Lightweight frontend architecture

| Role | Current implementation |
| --- | --- |
| UI | `index.html` templates, `style.css`, SVG assets and rendering functions in `app.js` |
| Interaction use cases | `RoomActions` in `room-actions.js` loads state, executes room actions, recovers after a rejected move and coordinates synchronization and account operations |
| Service boundary | `RoomActions` receives a service exposing room, profile and account operations. Room operations return snapshots; profile and account operations have their own responses |
| Communication adapter | `RoomApi` in `room-api.js`, using `fetch` and `response.json()` |
| Composition | `main.js` connects `RoomApi` to `RoomActions` and passes the actions to `startApp()` |

`app.js` handles browser events, square selection and rendering. `RoomActions` can run with a service double and without browser elements. The backend validates every submitted move.

## Communication contract

For an unregistered guest, game-service calls `POST /players/resolve` with the canonical UUID credential from its server-side browser session. The player identifier preserves the existing SHA-256 mapping and historical seats. The backend also asks registration whether that player has an account; registered and inactive players must authenticate rather than continue under the old guest credential. Failed registration lookups return `503` instead of granting guest access.

`PUT /players/name` on the player-service origin accepts JSON with `credential` and `name`, and returns the same identifier with the updated name. Names are trimmed and must contain between 1 and 40 characters. Invalid requests leave the previous name unchanged. This is an independent profile operation: creating or joining a room does not rename the profile. A new game-service session loads the saved profile name; existing sessions retain their current name. Names recorded in earlier rooms and games remain unchanged. Profiles are stored in `.regalia/players.sqlite` and retain their names and identifiers after the player service restarts. Storage failures return `503` and preserve the previous profile.

If the player service is unavailable, opening a new game-service session returns `503` without issuing a cookie or changing a game. Existing sessions can continue playing. The browser continues to communicate with the web server.

`GET /api/profile` loads the current player profile and refreshes its cached session name. `PUT /api/profile` accepts JSON with `name` and `token` and updates that profile. Both routes require a valid game-service session, initialized by `GET /api/state`, and return `{ "profile": { "id": "...", "name": "..." }, "token": "..." }`. The server obtains the guest credential or authenticated token from its session; supplied `id` or `credential` fields do not choose the target player. The browser never needs to read its HttpOnly cookie.

An absent or expired profile session returns `401` without issuing a new cookie. Invalid update tokens return `403`; invalid JSON or names return `400`; unsupported content types return `415`; oversized bodies return `413`; and unavailable or invalid player-service responses return `503`. Successful updates change the cached viewer name while preserving the session identity, token, room, board and recorded participants. After a failed acknowledgement, `GET /api/profile` can reload the actual saved name before a retry.

In the Room tab, use **Saved profile name** and **Save profile name** to persist your public name. **Name for this room** is a separate encounter name: creating or joining a room does not save the profile. The saved name prefills the encounter field until the user edits it, and existing games retain their recorded participant names. The frontend queries the saved profile after a failed update without automatically repeating the write. If that query also fails, saving remains disabled until **Load saved name** succeeds. Room synchronization continues independently of the player service.

`POST /games` creates a game from a JSON object containing `name` and the `token` obtained from `GET /api/state`. Send both requests with the same browser cookie. A successful response has status `201`, includes the game `id`, `room` and `pieces`, and provides its URL in the `Location` header. Invalid JSON or names return `400`, invalid tokens return `403`, oversized bodies return `413` and unsupported content types return `415`.

`GET /games/{id}` uses the room code in the URL and returns the stored game identifier, a `room` object with players, turn, result and move history, and the `pieces` map. Newly coordinated rooms have a game UUID separate from their code. Anyone with the code can consult this read-only endpoint. For example, open `http://127.0.0.1:8080/games/ABC123` with an existing room code. A missing game returns `404`.

`PUT /games/{id}` records a move from JSON containing `token`, `from`, `to` and an optional `promotion`. Use the player's browser cookie and its token. For example, `{ "token": "...", "from": "e2", "to": "e4" }`. A successful response has status `200` and the same structure as the game query. The server validates membership, turn and chess rules before saving. Rejected moves return `400`, invalid tokens `403` and missing games `404`. JSON content and body limits match `POST /games`. All game routes are accessible directly on the game-service port or through the web server.

The frontend creates games with `POST /games` and sends moves with `PUT /games/{id}`, using JSON bodies. After either action, it loads `GET /api/state` to update the board, viewer and connection status. **Join a room** sends `code`, `name` and the current CSRF `token` as JSON to `POST /api/rooms/participants` and receives the room snapshot. **Refresh game** also reads `GET /api/state`. **Stop viewing this room** sends the current CSRF `token` as JSON to `DELETE /api/rooms/view`. The route requires an active session and returns a board preview with `room: null`. It preserves the player's seat, stored position and moves. An inactive session returns `401` and a mismatched token returns `403`. The former `POST /api/action` endpoint returns `404`. JSON responses contain the players, board, turn and history, or an error message. The `presence` object reports `whiteConnected` and `blackConnected` while viewing a room. `room.inCheck` indicates that the player to move is in check. `room.winner` contains `White` or `Black` after checkmate and is otherwise `null`. `room.stalemate` is `true` after a draw by stalemate. A move can include a `promotion` choice of `queen`, `rook`, `bishop` or `knight`. Supplied choices appear in the move history. The server defaults to a queen when a pawn promotes without a choice.

## Data model and connecting users

| Model | Data and relationships |
| --- | --- |
| `User` | Identifier and name; no authenticated account |
| `Room` | Shared code, White user, optional Black user and one game |
| `Game` | Identifier, current `State` and immutable list of moves |
| `State` | Board, current turn, optional en passant target and castling rights |
| `Board` | Immutable mapping from `Square` to `Piece` |
| `Move` | Origin, destination and optional promotion choice |

At startup, `Main` initializes `SqliteDatabase` with `game-service/src/main/resources/schema.sql` and passes it to the repository. The `rooms` table stores the code, game identifier, players and creation time. Creating a room registers its game in `games` and the assigned player IDs in `game_seats` in one transaction. When a player takes the Black seat, the game assignment and room update commit together. New games store their ordered moves and promotion choices in `game_moves`, keyed by game identifier and move number. Games created before that table use `moves` by room code. Loading either format checks the move sequence and replays the board, turn and result.

The player service initializes `player-service/src/main/resources/player-schema.sql` explicitly at startup. The `players` table contains only `id` and `name`; it does not store the browser credential or write the room database. A saved profile can be queried through `POST /players/resolve` with its original credential. Generated database files are excluded from Git.

The creator receives a six-character room code and plays White. The second user enters that code and plays Black. A third player is rejected. For local testing, use a normal and a private browser window. Tabs in one profile share the same session. Click a piece and then a destination. Players, turns and moves update automatically by requesting the current state every two seconds while viewing a room. A player appears disconnected after 15 seconds without an API request or when they stop viewing the room. Their seat and move history are preserved. Refresh remains available for an immediate check.

The server rejects moves that leave the moving player's king in check or attempt to capture the opposing king. Both players see which king is in check and can review the final position and move history after checkmate or stalemate. When a pawn reaches its last rank, the browser asks the player to choose a promotion piece. En passant is available on the immediate reply to an opposing pawn's double step. To castle, select the king and move it two squares toward the rook. The server checks castling rights, the path and the king's safety.

### Room, game and identity contracts

These contracts describe the current application and the constraints for separating matches from games. Matches-service supports read-only queries; its room coordination writes remain planned. Registration, authentication, the public backend account adapter and the HTML account controls are implemented.

| Concept | Identity and guarantees |
| --- | --- |
| Room | `Room.code()` identifies the shared encounter and its two seats. Creating a room assigns White; entering with a different player can assign Black. Reopening with an existing participant preserves that participant, game and history. |
| Game | `Game.id()` identifies the chess game. The state and ordered moves determine its position and result. Coordinated creation assigns a separate game UUID. The public route `/games/{id}` looks up the room code. |
| Participant | The `User` stored in `Room.white()` or `Room.black()` records a stable player identifier and the name used when taking that seat. Membership compares identifiers; a matching name grants no membership. A profile rename cannot replace this historical value. |
| Profile | `player-service` owns the current public name for a stable `User.id()`. Its name may differ from the names in recorded encounters. The player repository never writes rooms or moves. |
| Acting player | The backend verifies the account cookie through authentication or resolves an unregistered guest. Writes also require that browser session's CSRF token. Browser-supplied identifiers, credentials or another session's token cannot select the actor. |
| Viewed room | The session's current room selects the board returned by `/api/state` and affects presence. It does not allocate a seat or define membership in other rooms. A participant can submit a legal move to a room they belong to while viewing another room. |
| Account | Registration preserves a stable player association. Game-service verifies its authenticated session before protected operations. Registration, logout and deactivation cannot restore historical account permissions through the former guest credential. The remaining UI work does not change these server checks. |

`User` is the existing immutable identifier-and-name value used for both profiles and historical participants. These roles do not require duplicate `Player` or `Participant` classes at this stage. A distinct actor type or internal service port will be introduced when an implemented use case needs its contract.

| Operation | Preconditions and result | Rejection and failure guarantees |
| --- | --- | --- |
| Create | A valid creator and an unused room code produce a waiting room and initial game in one local save. | Invalid input leaves existing rooms unchanged. Without an operation key, public `POST /games` generates a code and creates a new room for each accepted request. Its optional keyed mode is described below. |
| Enter or reopen | A non-member can take the free Black seat. `EnterRoomUseCase` returns the existing room for an already seated identifier, even if its current profile name differs. | A third player or missing room is rejected without assigning a seat or changing the game. Direct `Room.join` remains stricter and rejects an identifier already seated. |
| Move | The acting identifier must occupy a seat, both players must be present in the room model, its color must have the turn and the move must satisfy the chess rules. | A rejected move preserves participants, position, turn and history. Possessing a room code or a valid token for another session does not authorize a move. Online presence is not an additional chess permission. |
| Query a game | `GET /games/{id}` returns the game for a known code without joining, creating a session or changing the viewer's selected room. | A missing game returns `404` and does not create one. The current read policy allows anyone with the code to consult this endpoint; changing that policy belongs to the account and history work. |
| Query viewer state | `/api/state` returns the selected room or a board preview, and manages the browser session and presence. | This operation can initialize a session; it does not create a room, record a move or perform hidden room recovery. |
| Update profile | An active session, its token and a valid name select the session's player profile. A valid service response refreshes that session's cached name. | Identity and historical participants remain unchanged. A lost acknowledgement may follow a successful remote write; query `/api/profile` before another attempt rather than claiming that the remote write was rolled back. |

`CreateRoomOnceUseCase` provides an application-level creation path through the atomic `RoomCreationStore`
port. Its immutable `RoomCreation` contains an exact operation key of 1–128 characters and the initial waiting
room. The original payload includes the room code, game identifier and recorded creator identifier and name.
Repeating the same key and payload returns the current room, including any opponent and moves already recorded.
A different payload or another key for an occupied code is rejected without changing rooms or consuming the key.

Both room adapters implement this contract. SQLite stores the original request in `room_creations`, added by
`schema.sql`, and commits it with the initial room. A failed key write rolls back the room insert. The first
statement inserts the room only if absent, acquiring the write lock before reading the creation key; concurrent
retries cannot overwrite existing history. Keys survive a restart, while the memory adapter retains them only
for its own lifetime. Legacy rooms cannot be claimed by supplying a new key. This does not coordinate concurrent
moves across service replicas. Public POST /games now exposes this path with an optional operation key;
the frontend submits keyed requests, which go through matches-service in Compose.

For retryable HTTP creation, send `POST /games` with JSON such as:

```json
{ "name": "Alice", "token": "current-csrf-token", "operationKey": "unique-creation-request", "code": "ABC123" }
```

Keep the same operation key, room code and encounter name when retrying. The operation key is exact and
case-sensitive, contains 1-128 characters and cannot be blank or null. The code uses 1-30 letters, digits,
hyphens or underscores; it is trimmed and converted to uppercase. The actor comes from the verified browser
session. Supplied player identifiers cannot choose another actor. The normal JSON, body-size and CSRF checks
still apply. After signing in again, use the current CSRF token with the original creation fields.

The initial request and an accepted retry return `201`, the same `Location` and the current game response,
including any participants and moves recorded since creation. A changed payload, another actor using the key,
or an occupied code belonging to a different creation returns `409`. Invalid creation fields return `400`,
invalid CSRF tokens `403`, expired account sessions `401` and unavailable storage `503`. Rejected requests
preserve the selected room, viewer name and existing game. A failed key write also removes its room insert,
allowing the same operation to be retried later. With no operationKey field, the original generated-code
behavior remains available; such requests are separate creations. The browser controls use the keyed mode described next.

The **Create a room** button now prepares one operation key, a six-character code and the original encounter
name. `RoomActions` saves that request, including its player identifier, in the tab's session storage before
submitting it through `RoomApi`. Passwords, guest credentials, account bearer tokens and CSRF tokens are not
stored in that record. A retry first loads the current player session and uses its fresh CSRF token. It sends
the original creation fields and checks the returned room and player before clearing the saved request.

After an uncertain result, **Retry creating room** recovers the same creation, including after a page reload.
A successful read of the current board alone does not clear the retry: the keyed creation still confirms the
operation. Name editing, joining and moves remain disabled while that confirmation is pending. A different
player cannot replay the saved request. Rejected requests show the server error and offer **Discard retry**
before editing the details. Discarding clears only the tab's retry record; it does not delete any saved room.
Closing the tab ends its session-storage lifetime. Creation requires available session storage; a storage
failure before saving the request prevents an untracked POST. Other room operations use their existing API.

The optional internal creation contract is `POST /internal/rooms` in game-service. Its Java `Main` enables
this route only when `REGALIA_MATCHES_TOKEN` is set to a private random token of 32-128 URL-safe letters,
digits, underscores or hyphens. Invalid configuration prevents startup; an absent variable leaves the route
unregistered. The caller must send the matching `Authorization: Bearer ...` header and JSON containing
`operationKey`, `code`, `playerId` and `name`. The code must already match `[A-Z0-9_-]{1,30}`.
The optional `gameId` is a lowercase UUID. When omitted, the game identifier is the room code.
Include the same identifier when retrying a request with an explicit ID. Changing it for the same
operation key or using it for another room returns `409`. A browser
cookie, account bearer or JSON `token` field does not grant coordinator authority. Authentication precedes
body parsing. Requests require `application/json` and are limited to 8192 bytes.

`InternalRoomCommandsHandler` delegates creation to `CreateRoomOnceUseCase` and its transactional
store. Success and identical retries return `201`, `Location: /games/{code}` and the current game response,
including moves recorded since creation and the original `createdAt` timestamp in UTC. Conflicts return
`409`; invalid input returns `400`, missing or wrong coordinator authentication `401`, oversized bodies
`413`, unsupported content types `415` and unavailable
storage `503`. The operation neither creates nor selects a browser session. It still stores the room
and game together.

`InternalGameCommandsHandler` handles game creation and reads. Its `PUT /internal/games/{gameId}` route
creates a standalone game from a lowercase UUID and a JSON body with
`operationKey` and `whiteId`. It uses the same coordinator credential and request limits. SQLite registers
the operation, game and White assignment in a single transaction. Success and identical retries return
`201` with the current game and a `Location` pointing to its private read route. Reusing the key with a
different request or the game ID with a different key returns `409`. For coordinated room creation,
the request also includes `roomCode` and `whiteName`. Game-service uses its existing room transaction
to keep entry and move operations available and returns the recorded room and creation time. The
standalone form saves the game and White assignment. The route is private to the Compose network.

The matches-service adapter `HttpGameCommands` implements the `GameCreator` port against the configured
game-service origin. It sends the reserved operation key, room code and creator to the URL for the
requested UUID. Reservations without a UUID can still recover through `POST /internal/rooms`.
It checks the returned room code, recorded White player and requested UUID before
accepting the result. An HTTP `409` becomes a creation conflict. Other failures leave the outcome
unconfirmed so the caller can retry with the same key and payload. Both game adapters share the JSON
decoder and the HTTP response size and time limits.

The optional matches-service handler accepts `POST /internal/matches` with the operation key, room
code, player identifier and recorded name. It checks a dedicated gateway bearer before reading the
JSON. The gateway must obtain the player identifier from the verified browser session and validate
the CSRF token at the public entry point. The request carries the resulting player identifier and
name. The two directions use separate service credentials. A browser cookie or the credential
used by matches-service to call game-service cannot authorize a gateway request.

The handler delegates to `CreateMatchUseCase` and returns `201` with `code` and `gameId` after storing
the confirmation. An identical retry recovers the same creation. A conflicting creation returns `409`,
and unavailable storage or an unconfirmed response from game-service returns `503` with instructions
to retry the same request. Invalid authentication returns `401`. Requests require JSON up to 8192
bytes and produce a response with no browser cookies. In Compose, game-service sends the verified
player identifier and room name through `HttpMatchesService`. It releases the room lock during the
call so the coordinator can request the actual game. After confirmation, it loads the participants
from the catalog and the game state by UUID, then verifies the session before selecting the room
and returning the public response.

The matches-service creation store uses the SQLite JDBC dependency and its own `match-schema.sql`.
`SqliteMatchCreationStore` initializes `/data/matches.sqlite` in Compose. The optional fourth
matches-service argument supplies a path for direct execution, defaulting to `.regalia/matches.sqlite`.
A new reservation records the operation key, unique room code, creator and a requested game UUID
before contacting game-service. It remains pending until that UUID is confirmed. Repeating the same
reservation after a restart returns the stored request. Pending reservations created before the UUID
field existed keep their original request format and can recover the game already created for them.
Changing the request or confirming a different game returns a conflict. One game can be linked to one reservation.
The coordinator commits the reservation before calling game-service. On success it confirms the game
reference and saves the room catalog entry in one SQLite transaction. A lost game reply or failed local
write leaves a pending reservation. Repeating the same request after restart resends the stored payload
through `GameCreator`, which recovers the game and
its moves. Once confirmed, future retries return the stored reference directly. Integration tests cover
these cases with temporary databases. A definitive `409` from game-service records the rejected
operation key and releases the pending reservation in one local transaction. Repeating that key
returns the same conflict after restart. A new key may reserve the code and still requires acceptance
by game-service. Transport failures and failed confirmation writes keep the reservation pending.
For direct Java runs, game-service delegates keyed requests when `REGALIA_MATCHES_ORIGIN` is set and
both credentials are configured. Its local keyed mode is available when that origin is unset.

For room entry, game-service verifies the browser session and CSRF token before passing the player to
`POST /internal/matches/participants`. For a waiting room in the catalog, matches-service reserves
the Black seat in SQLite before asking game-service to apply the selected player's identifier to
that game. The call to `POST /internal/rooms/participants` includes the expected game identifier
and uses the private coordinator credential. Game-service checks the identifier and updates the
local assignment used to validate moves. After confirmation, matches-service records Black and
removes the reservation in one transaction. Other players cannot take a reserved or confirmed seat.

A lost reply or failed confirmation returns `503` and keeps the reservation with the original
display name. The same player can retry after a restart. A definitive entry rejection releases
that player's reservation. Re-entry preserves the participants and movements, and a full or missing
room returns `400`. For rooms outside the catalog, matches-service records the result of the existing
game-service entry flow. Without the matches-service origin, the public route uses the local entry
use case. After coordinated entry, game-service reads the confirmed participants and game by UUID,
then verifies the original session before selecting the room. `GET /api/state` uses the local room
when available and can rebuild the selected room from the catalog and game by UUID. After a catalog
lookup, it checks that the same player still has that room selected before sending the board.

Room creation uses `RoomRepository` or `RoomCreationStore`. Taking the Black seat uses `BlackSeatWriter` to update the room
and game assignments in one transaction. `GameHistoryWriter` saves turns from the expected game and its assigned player IDs.
Both turn flows receive the current game and assigned player IDs. They check the moving player's ID
against the seat for the current turn before applying chess rules. For coordinated rooms, the public
move route resolves the room code through matches-service and reads the game and its seats by UUID.
The catalog's participant IDs must agree with the saved game seats. Rooms created locally with the
code as their game identifier, including Stockfish duels, use the local room. The HTTP adapter verifies
the active player again before saving the turn and includes the recorded player names in the response.
For games with a `game_seats` row, SQLite checks the player IDs and current position by game identifier
within the transaction that writes the moves. For games without a `game_seats` row, SQLite looks up the
stored room by game identifier to check the seats and find the existing history.
The history writer starts an immediate SQLite transaction before reading the current position. When
two writers submit moves from the same position, the second checks the position after the first
commits. A changed position or participant assignment returns `409`. A failed history write preserves
the saved moves. Both ports currently share the same database.

Examples checked by the current contracts:

| Situation | Expected result |
| --- | --- |
| Alice saves a new profile name and reopens an earlier room | Same player identifier and seat; the room retains its original participant name and moves. |
| Another identifier uses the name Alice | The name gives no authority over Alice's games. |
| Bob belongs to room A and sends his valid token plus Alice's claimed `userId` to move in room B | Rejected with `400`; both rooms and both existing viewer states are preserved. |
| Bob sends Alice's token with Bob's browser cookie | Rejected with `403`; the token is bound to its own session. |
| Alice belongs to rooms A and B, views B, then submits a legal move to A | Only A's game advances; B stays selected and unchanged, and A retains its recorded participants. |
| A game response is lost after a move may have been saved | Read the game and ordered history before retrying. The current move endpoint has no operation-key deduplication contract. |

`GameHttpIntegrationTest.movingUsesRoomMembershipRatherThanTheViewedRoomOrClaimedPlayerIdentity` checks the two-room cases. The existing room use-case, repository, profile and HTTP checks cover reopening, historical names, rejected writes and read-only game queries.

### Planned ownership and extraction sequence

The target owner of room codes, seats, participant snapshots, encounter creation time and the game reference is `matches-service`. `game-service` will own chess state, moves and result, and must have a verified assignment of the player identifier authorized for each color. `player-service` remains the profile owner. Until the extraction is implemented, the current `Room` aggregate and the room-and-move transaction remain together in `game-service`.

The creation and entry contracts authenticate the gateway and the coordinator on their respective incoming requests. Public operations pass the player identifier resolved from the verified session. The coordinator uses the UUID creation route and reserves Black for cataloged rooms. Game-service still applies that assignment through its local room transaction. Reads must not trigger internal participant updates or acquire cross-service locks.

The planned application-level operations at that boundary are:

| Planned operation | Required input | Guarantee |
| --- | --- | --- |
| Create a game | Stable operation key, requested game identifier and the reserved White player identifier, from the trusted encounter coordinator | The same key and payload return the same game. A conflicting key or payload cannot replace an existing game or White assignment. |
| Assign Black | Stable operation key, game identifier and the reserved Black player identifier, from the trusted encounter coordinator | White and Black must differ. Black is assigned once; replaying the same completed operation returns its outcome, while another player cannot replace the occupied seat. |
| Read a game | Game identifier and the actor required by the eventual read policy | Return the game, assigned player identifiers, current state and ordered history without changing seats or recovering pending operations. |
| Submit a move | Game identifier, server-verified acting player, move, expected move count and stable operation key | Check membership, turn, expected state and chess rules. A repeated completed operation returns its outcome; a conflicting state or payload is rejected without appending another move. |

The current keyed public creation and optional internal room-creation route provide deduplication within
the existing Room aggregate. The internal route accepts a game identifier independent of the room code.
The coordinator allocates that identifier when it reserves a new room. The storage split, seat assignment
and move deduplication remain part of the extraction.

The migration must preserve these steps:

1. Prepare separate room-coordination and game-access operations inside the current process, keeping the same transaction and behavior. No service may start writing another service's tables.
2. Apply the ownership split to new rooms. Preserve the association between each new room code and game identifier, the names recorded when players take their seats, the creation time and the ordered moves.
3. Before distributing creation or joining, implement stable operation keys, retry handling and a visible incomplete state when necessary. A retry with the same key and payload must return the same outcome; a conflicting payload must be rejected. Reserve a seat once, and never report a room as ready until its game and authorized participants agree.
4. Verify failures after game creation, after seat reservation and after a write whose response is lost. A retry or explicit recovery must complete or report the incomplete operation without duplicate games, changed seats or lost moves. Queries stay read-only. Cut over to one writer per data set only after this behavior and a recovery procedure have been checked; retain the previous storage for recovery during the migration.

These requirements cover the remaining extraction. Game-service still owns the room-and-move transaction and supplies the verified identity for coordinated creation.

## Incorporated idea

Players can reopen a room with its shared code and continue their game, even after restarting the server. Use the original browser sessions and keep their cookies to retain each player's seat. After restarting, reload Regalia and join again with the room code.

## Required screenshots

User-provided captures from room `84A4FF`, with Ezequiel1 playing White and Ezequiel2 playing Black. These captures show an earlier game recorded before SQLite storage was added.

Board with both players:

![Board with Ezequiel1 and Ezequiel2](docs/screenshots/board.png)

Room and shared code:

![Room 84A4FF and shared code](docs/screenshots/room.png)

Game with recorded moves:

![Room 84A4FF with eight recorded moves](docs/screenshots/history.png)

## Verification

Run the Java checks that do not require Docker from the repository root:

```bash
mvn test
```

The Java suites contain 292 cases, including ten opt-in deployment checks and one opt-in check against a local Stockfish executable. The browser history checks cover account recovery, identity isolation and deactivation. The history check covers gateway authentication, both seats, historical names, newest-first order and queries while game-service is offline. Match queries cover recorded dates, rooms outside the catalog and inconsistent or unavailable catalog data. The room catalog checks cover historical dates and names, repeated entry, and late or conflicting confirmations. The room-entry checks cover gateway authentication, existing rooms, concurrent claims for Black, re-entry and a temporary coordinator outage. The coordinated creation change passed the Java reactor, including the Docker suite and a focused regression check for delayed creation while the browser selects a different room. Two new rejection checks cover release and recovery after restart, atomic rollback, and retention of later or confirmed reservations. Two creation-coordination checks cover a lost game reply and a failed confirmation write, preserving the original game on retry. Four new storage checks cover reopening a pending reservation, preserved game references, exclusive room codes, conflicting assignments and a failed confirmation that can be retried. Two additional integration cases cover the trusted gateway handoff, retry confirmation, conflicting actors and rejection before game creation. Three creation-client cases cover an authenticated retry against game-service, preserved moves, conflict handling, false confirmations and redirect handling. The 24 game-service cases for internal creation cover coordinator authentication, browser session isolation, keyed retries, conflicts, rejected input, transport limits and unavailable storage. Four added HTTP cases cover keyed creation, preserved history and session state, storage failure and restart recovery, another browser using the same account and expired-account rejection. Six added creation checks cover both adapters, conflicting requests, distinct game identifiers, retained history, concurrent retries, additive schema initialization, restart recovery and transaction rollback. The new coverage includes nine public account-permission HTTP scenarios against the four independent services and a malformed account-response adapter check. They cover registration, cookie and CSRF handling, historical identity and names, login in another browser, restart recovery, logout with a missing account cookie, expiry, deactivation, rejected requests with former guest credentials, failed dependencies and rejected writes. The Docker checks cover frontend assets, proxy contracts, guest recovery, service failures and account login, profile and history recovery. They also verify that browser creation uses matches-service and preserves the room and moves when that container is recreated. The suite also covers the direct game API, registration, authentication, chess rules and repository contracts.

To verify the disconnection notice, set one browser window to Offline in its developer tools. Wait for the other player to see the notice, then restore the connection. Both players can continue with the same turn and move history.

Run the twenty-seven frontend interaction and HTTP adapter tests with Node.js 24:

```bash
node --test chess-frontend/src/test/javascript/*.test.mjs
```

Ten creation checks cover lost acknowledgements for rooms and Stockfish duels, reload recovery, current CSRF tokens, actor changes, explicit discard, unavailable or malformed storage, cleanup failures, concurrent clicks and mismatched confirmations. Seven account checks cover control-session recovery, CSRF rotation shared with game writes, public request contracts, malformed metadata, expired access, lost acknowledgements and stale synchronization. Six profile checks cover profile responses without board data, explicit profile writes, separate encounter names, lost acknowledgements, rejected names and stale background responses. A separate temporary deployment with a discarded creation acknowledgement verified retry after reload, recovery of the same room code, explicit discard without deleting the saved room, reopening that room and the mobile layout. Browser checks also cover registration, wrong-password rejection, sign-out, sign-in from another cookie context, account deactivation observed by another session, saved board and history during access loss, authentication failure and recovery, desktop and 390-pixel mobile layouts, saving and reloading a profile, preserving an edited encounter name and historical participants, rejecting a blank name, recovering after a player-service restart and the mobile layout.

With Docker running, enable the eleven Java deployment checks:

```bash
mvn -Dregalia.docker.tests=true test
```

`DockerDeploymentIntegrationTest` in `chess-frontend` creates its own Compose project, selects a free local port, builds and starts the Compose deployment and checks the generated NGINX configuration. It checks Consul registration and the health status of a stopped and restarted service. It verifies markup, JavaScript MIME types, piece assets, separation of player text from the HTML document, browser cookies, room creation and joining, moves, profiles, historical names, `Location` and `Allow`, rejected requests and the 8192-byte body boundary. It recreates the player, game and matches containers for guest recovery, and the account and game containers for authenticated recovery. Both paths preserve the recorded participants, profile and moves and allow play to continue. The guest recovery check also verifies that both players recover the original catalog entry and can read the saved position and moves without joining the room. A stopped game service and a paused, unresponsive game service both produce JSON with status `503`; the frontend remains accessible. The test removes only its own containers and temporary data volumes, and leaves command logs under `chess-frontend/target/docker-check-*`. Its Java test dependencies are test-scoped; the frontend runtime remains HTML, CSS and JavaScript. Python is not required to build, run or verify this deployment.

The replica check starts a temporary game-service instance while NGINX is running. It stops the two
original game instances and reads the same browser session through the new instance. It then
restarts Consul and waits for both groups to pass their health checks. It removes one registration
from each group, checks that the running replicas register themselves again and creates a room
through the same NGINX process.

A manual walkthrough with a normal browser window and a private window also confirmed saved profiles, shared rooms, alternating turns, rejected moves, preserved historical participant names and continued play after restarting both Java services. Stopping and starting the game service preserved the recorded moves and allowed the players to reopen their room.

To verify the frontend service boundary, open Regalia and run this in the browser console. The test service should log `null` and `DEMO01` and send no API requests for these calls.

```javascript
const { RoomActions } = await import('/room-actions.js');
const preview = { viewer: { id: 'demo', name: 'Guest' }, room: null, pieces: new Map() };
const actions = new RoomActions({
  state: async () => preview,
  action: async (action, { name }) => {
    if (action !== 'create') throw new Error('Unexpected action');
    const viewer = { ...preview.viewer, name };
    return { ...preview, viewer, room: { code: 'DEMO01', turn: 'White', white: viewer, black: null, moves: [] } };
  }
});
console.log((await actions.load()).room);
console.log((await actions.perform('create', { name: 'Alice' })).room.code);
```

### Stockfish duels

In the Room panel, enter your name and select **Play Stockfish**. Play as White
on the regular board. Once your turn is confirmed, the move list shows your
move and the engine's reply.

The game-service image bundles Stockfish 19 for Linux AMD64 or ARM64. The build downloads and verifies the relevant release archive. The image sets `REGALIA_STOCKFISH_PATH` to the bundled executable. The Docker suite checks that the executable can return a move inside the game-service container. The archive includes the engine license and release notices. [Stockfish 19 source and binaries](https://github.com/official-stockfish/Stockfish/releases/tag/sf_19)

With an active browser session, send `PUT /api/stockfish/games/{code}` with
JSON fields `name` and `token` to start a duel. The player takes White and
Stockfish takes Black. Repeating the request with the same code and player
opens the existing duel. An occupied code belonging to another game returns
`409`.

Submit moves through `PUT /games/{id}` as in a two-player game. A successful
response includes both the player's move and Stockfish's reply. If the player
ends the game, only the finishing move is recorded. A failed engine search
returns `503` and leaves the saved board and history ready for a retry. The
duel and its moves are stored in the game-service database. Preparing the turn
uses the game state and the assigned player IDs. The HTTP response includes
the room code and recorded player names.

The adapter passes a recorded game's moves to Stockfish over UCI and checks the suggested move against Regalia's chess rules. The check against a real engine requires the path to a local [Stockfish executable](https://github.com/official-stockfish/Stockfish/releases/tag/sf_19). In PowerShell, run:

```powershell
$env:REGALIA_STOCKFISH_PATH = 'C:\path\to\stockfish.exe'
mvn -pl game-service -am '-Dtest=StockfishEngineTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

Browser verification with two independent sessions confirmed JSON creation and moves, recovery after an invalid move, automatic synchronization, leaving and rejoining, and promotion to a knight. The three `Main` classes were also run as independent processes: both players retained their identities and continued a saved game after all processes restarted. In browser developer tools, the Network panel should show `POST /games` when creating a room and `PUT /games/{id}` when moving, both with JSON bodies. A selected piece remains selected across unchanged state checks.
