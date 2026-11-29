CREATE TABLE snapshot (
                          id            BIGSERIAL PRIMARY KEY,
                          election_code VARCHAR(32) NOT NULL,
                          source_url    TEXT NOT NULL,
                          captured_at   TIMESTAMPTZ NOT NULL,
                          sha256        CHAR(64) NOT NULL UNIQUE,
                          raw_bytes     INTEGER NOT NULL CHECK (raw_bytes >= 0),
                          ingested_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE territory (
                           id          SERIAL PRIMARY KEY,
                           code        VARCHAR(16) NOT NULL UNIQUE,
                           name        VARCHAR(120) NOT NULL,
                           level       VARCHAR(24) NOT NULL CHECK (level IN ('NATIONAL', 'AUTONOMOUS_COMMUNITY', 'PROVINCE', 'MUNICIPALITY')),
                           parent_code VARCHAR(16),
                           total_seats INTEGER CHECK (total_seats >= 0)
);

CREATE TABLE party (
                       id         SERIAL PRIMARY KEY,
                       code       VARCHAR(32) NOT NULL UNIQUE,
                       short_name VARCHAR(64) NOT NULL,
                       full_name  VARCHAR(200),
                       color_hex  CHAR(7)
);

CREATE TABLE count_progress (
                                snapshot_id  BIGINT NOT NULL REFERENCES snapshot(id) ON DELETE CASCADE,
                                territory_id INTEGER NOT NULL REFERENCES territory(id),
                                census       BIGINT CHECK (census >= 0),
                                counted_pct  NUMERIC(5,2) NOT NULL CHECK (counted_pct >= 0 AND counted_pct <= 100),
                                turnout_pct  NUMERIC(5,2) CHECK (turnout_pct >= 0 AND turnout_pct <= 100),
                                valid_votes  BIGINT CHECK (valid_votes >= 0),
                                blank_votes  BIGINT CHECK (blank_votes >= 0),
                                null_votes   BIGINT CHECK (null_votes >= 0),
                                PRIMARY KEY (snapshot_id, territory_id)
);

CREATE TABLE result (
                        snapshot_id  BIGINT NOT NULL REFERENCES snapshot(id) ON DELETE CASCADE,
                        territory_id INTEGER NOT NULL REFERENCES territory(id),
                        party_id     INTEGER NOT NULL REFERENCES party(id),
                        votes        BIGINT NOT NULL CHECK (votes >= 0),
                        vote_pct     NUMERIC(5,2) CHECK (vote_pct >= 0 AND vote_pct <= 100),
                        seats        INTEGER NOT NULL DEFAULT 0 CHECK (seats >= 0),
                        PRIMARY KEY (snapshot_id, territory_id, party_id)
);

CREATE INDEX idx_snapshot_election_captured
    ON snapshot (election_code, captured_at);

CREATE INDEX idx_count_progress_territory
    ON count_progress (territory_id, snapshot_id);

CREATE INDEX idx_result_territory_party
    ON result (territory_id, party_id, snapshot_id);