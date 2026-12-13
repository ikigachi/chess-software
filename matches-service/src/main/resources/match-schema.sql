CREATE TABLE IF NOT EXISTS match_creations (
    operation_key TEXT NOT NULL PRIMARY KEY,
    code TEXT NOT NULL UNIQUE,
    creator_id TEXT NOT NULL,
    creator_name TEXT NOT NULL,
    requested_game_id TEXT,
    reserved_at TEXT,
    game_id TEXT UNIQUE,
    CHECK (game_id IS NULL OR length(trim(game_id)) > 0)
);

CREATE TABLE IF NOT EXISTS rejected_match_creations (
    operation_key TEXT NOT NULL PRIMARY KEY
);
