-- V2: Analytical views for Election Night Replay (CTEs + Window Functions)

-- 1. National timeline cut-by-cut with seat and vote-share deltas
CREATE OR REPLACE VIEW v_national_seat_timeline AS
WITH ordered_snapshots AS (
    SELECT
        id AS snapshot_id,
        election_code,
        captured_at,
        ROW_NUMBER() OVER (PARTITION BY election_code ORDER BY captured_at, id) AS cut_number
    FROM snapshot
)
SELECT
    os.election_code,
    os.cut_number,
    os.captured_at,
    cp.counted_pct,
    cp.turnout_pct,
    p.code AS party_code,
    p.short_name AS party,
    p.color_hex,
    r.votes,
    r.vote_pct,
    r.seats,
    r.seats - LAG(r.seats) OVER (
        PARTITION BY os.election_code, r.party_id
        ORDER BY os.cut_number
    ) AS seat_delta,
    ROUND(
            r.vote_pct - LAG(r.vote_pct) OVER (
            PARTITION BY os.election_code, r.party_id
            ORDER BY os.cut_number
        ),
            2
    ) AS vote_pct_delta
FROM ordered_snapshots os
         JOIN territory t ON t.code = 'ES'
         JOIN count_progress cp ON cp.snapshot_id = os.snapshot_id AND cp.territory_id = t.id
         JOIN result r ON r.snapshot_id = os.snapshot_id AND r.territory_id = t.id
         JOIN party p ON p.id = r.party_id;

-- 2. Rural-to-urban early count bias (first cut ~5% vs final cut 100%)
CREATE OR REPLACE VIEW v_early_count_bias AS
WITH bounds AS (
    SELECT
        election_code,
        MIN(cut_number) AS first_cut,
        MAX(cut_number) AS last_cut
    FROM v_national_seat_timeline
    GROUP BY election_code
),
first_cut_data AS (
    SELECT
        tl.election_code,
        tl.party_code,
        tl.party,
        tl.counted_pct AS early_counted_pct,
        tl.vote_pct AS early_vote_pct,
        tl.seats AS early_seats
    FROM v_national_seat_timeline tl
    JOIN bounds b ON b.election_code = tl.election_code AND tl.cut_number = b.first_cut
),
final_cut_data AS (
    SELECT
        tl.election_code,
        tl.party_code,
        tl.party,
        tl.counted_pct AS final_counted_pct,
        tl.vote_pct AS final_vote_pct,
        tl.seats AS final_seats,
        tl.votes AS final_votes
    FROM v_national_seat_timeline tl
    JOIN bounds b ON b.election_code = tl.election_code AND tl.cut_number = b.last_cut
)
SELECT
    f.election_code,
    f.party_code,
    f.party,
    COALESCE(e.early_counted_pct, 0) AS early_counted_pct,
    f.final_counted_pct,
    COALESCE(e.early_vote_pct, 0) AS early_vote_pct,
    f.final_vote_pct,
    ROUND(f.final_vote_pct - COALESCE(e.early_vote_pct, 0), 2) AS vote_pct_shift,
    COALESCE(e.early_seats, 0) AS early_seats,
    f.final_seats,
    f.final_seats - COALESCE(e.early_seats, 0) AS seat_shift,
    f.final_votes
FROM final_cut_data f
         LEFT JOIN first_cut_data e
                   ON e.election_code = f.election_code AND e.party_code = f.party_code
WHERE f.final_seats > 0 OR COALESCE(e.early_seats, 0) > 0;

-- 3. Every provincial seat flip across consecutive cuts
CREATE OR REPLACE VIEW v_province_seat_swings AS
WITH ordered_snapshots AS (
    SELECT
        id AS snapshot_id,
        election_code,
        captured_at,
        ROW_NUMBER() OVER (PARTITION BY election_code ORDER BY captured_at, id) AS cut_number
    FROM snapshot
),
prov_series AS (
    SELECT
        os.election_code,
        os.cut_number,
        t.code AS territory_code,
        t.name AS province_name,
        t.total_seats,
        cp.counted_pct AS province_counted_pct,
        p.short_name AS party,
        r.votes,
        r.vote_pct,
        r.seats,
        LAG(r.seats) OVER (
            PARTITION BY os.election_code, t.id, r.party_id
            ORDER BY os.cut_number
        ) AS prev_seats
    FROM ordered_snapshots os
    JOIN territory t ON t.level = 'PROVINCE'
    JOIN count_progress cp ON cp.snapshot_id = os.snapshot_id AND cp.territory_id = t.id
    JOIN result r ON r.snapshot_id = os.snapshot_id AND r.territory_id = t.id
    JOIN party p ON p.id = r.party_id
)
SELECT
    election_code,
    cut_number,
    territory_code,
    province_name,
    total_seats,
    province_counted_pct,
    party,
    prev_seats,
    seats AS new_seats,
    seats - prev_seats AS seat_delta,
    vote_pct
FROM prov_series
WHERE prev_seats IS NOT NULL
  AND seats <> prev_seats;

-- 4. Battleground provinces ranked by total seat flips during the night
CREATE OR REPLACE VIEW v_province_volatility AS
SELECT
    election_code,
    territory_code,
    province_name,
    total_seats,
    COUNT(DISTINCT cut_number) AS active_swing_cuts,
    SUM(CASE WHEN seat_delta > 0 THEN seat_delta ELSE 0 END) AS seats_flipped,
    ROUND(
            SUM(CASE WHEN seat_delta > 0 THEN seat_delta ELSE 0 END)::NUMERIC / NULLIF(total_seats, 0),
            2
    ) AS flips_per_seat
FROM v_province_seat_swings
GROUP BY election_code, territory_code, province_name, total_seats;