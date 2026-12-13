CREATE TABLE IF NOT EXISTS main.match_catalog (
    code TEXT NOT NULL PRIMARY KEY,
    game_id TEXT NOT NULL,
    white_id TEXT NOT NULL,
    white_name TEXT NOT NULL,
    black_id TEXT,
    black_name TEXT,
    created_at TEXT NOT NULL,
    CHECK ((black_id IS NULL) = (black_name IS NULL)),
    CHECK (black_id IS NULL OR white_id <> black_id)
);

CREATE TABLE IF NOT EXISTS main.match_black_reservations (
    code TEXT NOT NULL PRIMARY KEY REFERENCES match_catalog(code),
    player_id TEXT NOT NULL,
    player_name TEXT NOT NULL
);
