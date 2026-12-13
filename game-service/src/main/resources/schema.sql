BEGIN;

CREATE TABLE IF NOT EXISTS rooms (
    code TEXT PRIMARY KEY NOT NULL,
    game_id TEXT NOT NULL,
    white_id TEXT NOT NULL,
    white_name TEXT NOT NULL,
    black_id TEXT,
    black_name TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((black_id IS NULL) = (black_name IS NULL))
);

CREATE INDEX IF NOT EXISTS rooms_by_game_id ON rooms(game_id);

CREATE TABLE IF NOT EXISTS games (
    id TEXT PRIMARY KEY NOT NULL
);

CREATE TABLE IF NOT EXISTS game_seats (
    game_id TEXT PRIMARY KEY NOT NULL REFERENCES games(id),
    white_id TEXT NOT NULL,
    black_id TEXT,
    CHECK (black_id IS NULL OR white_id <> black_id)
);

CREATE TABLE IF NOT EXISTS game_moves (
    game_id TEXT NOT NULL REFERENCES games(id),
    ply INTEGER NOT NULL CHECK (ply > 0),
    origin TEXT NOT NULL,
    destination TEXT NOT NULL,
    promotion TEXT,
    PRIMARY KEY (game_id, ply)
);

CREATE TABLE IF NOT EXISTS game_creations (
    operation_key TEXT PRIMARY KEY NOT NULL CHECK (length(trim(operation_key)) BETWEEN 1 AND 128),
    game_id TEXT NOT NULL UNIQUE REFERENCES games(id) DEFERRABLE INITIALLY DEFERRED,
    white_id TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS game_room_code_claims (
    code_claim TEXT NOT NULL PRIMARY KEY,
    game_id TEXT NOT NULL UNIQUE REFERENCES games(id)
);

CREATE TABLE IF NOT EXISTS moves (
    room_code TEXT NOT NULL REFERENCES rooms(code),
    ply INTEGER NOT NULL CHECK (ply > 0),
    origin TEXT NOT NULL,
    destination TEXT NOT NULL,
    promotion TEXT,
    PRIMARY KEY (room_code, ply)
);

CREATE TABLE IF NOT EXISTS room_creations (
    operation_key TEXT PRIMARY KEY NOT NULL CHECK (length(trim(operation_key)) BETWEEN 1 AND 128),
    room_code TEXT NOT NULL UNIQUE REFERENCES rooms(code),
    game_id TEXT NOT NULL,
    creator_id TEXT NOT NULL,
    creator_name TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS browser_sessions (
    credential_hash BLOB PRIMARY KEY NOT NULL,
    control_token TEXT NOT NULL,
    player_id TEXT,
    player_name TEXT,
    encrypted_account_token BLOB,
    room_code TEXT,
    last_seen INTEGER NOT NULL,
    last_active INTEGER NOT NULL,
    revision TEXT NOT NULL,
    CHECK ((player_id IS NULL) = (player_name IS NULL))
);

COMMIT;
