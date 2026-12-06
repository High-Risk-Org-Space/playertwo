-- Install keys are stored only as their SHA-256. state: 0 waiting, 1 approved, 2 blocked.
CREATE TABLE IF NOT EXISTS installs (id TEXT PRIMARY KEY, state INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL, day INTEGER NOT NULL DEFAULT 0, used INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS events (install TEXT NOT NULL, at INTEGER NOT NULL, mod TEXT, mc TEXT, loader TEXT, task TEXT, item TEXT, result TEXT, reason TEXT, step INTEGER, steps INTEGER, seconds INTEGER);
CREATE TABLE IF NOT EXISTS unrecognised (install TEXT NOT NULL, at INTEGER NOT NULL, mod TEXT, count INTEGER);
CREATE TABLE IF NOT EXISTS maps (install TEXT NOT NULL, at INTEGER NOT NULL, mod TEXT, mc TEXT, loader TEXT, task TEXT, item TEXT, reason TEXT, palette TEXT, cells TEXT);
CREATE INDEX IF NOT EXISTS events_at ON events (at);
