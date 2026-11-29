# Election Night Replay: Spain 2023 General Election

[![Java CI](https://github.com/0xAdlerauge/election-night-replay/actions/workflows/ci.yml/badge.svg)](https://github.com/0xAdlerauge/election-night-replay/actions/workflows/ci.yml)

A Java project that reconstructs the night of the 23 July 2023 Spanish general election (Congress of Deputies) from the official Ministry of the Interior datasets. It parses the raw fixed-width files, allocates seats with an exact D'Hondt implementation, simulates how results arrived through the night, stores the snapshots in PostgreSQL and publishes an interactive replay as a static page.

Live demo: https://0xadlerauge.github.io/election-night-replay/

## Overview

The Ministry publishes municipal-level results as `.DAT` files (fixed-width, ISO-8859-1). This project turns them into a sequence of 19 snapshots, from roughly 5% to 100% of the census counted, and measures how the national seat projection changes as larger municipalities report.

The simulation orders municipalities from smallest to largest census. This reproduces the rural-first bias seen on real election nights, where small towns report before the big cities.

## Tech stack

- Java 17, Maven
- PostgreSQL
- Flyway (schema and view migrations)
- Docker Compose (local database)
- GitHub Actions (CI)
- Static HTML/JS dashboard on GitHub Pages
## How it works

**1. Parsing** (`enr.official.OfficialDatParser`)
Reads the `03`, `05`, `06`, `07` and `08` files for 8,131 municipalities and 52 provinces. It skips summary district `99` to avoid counting multi-district cities twice, and matches the `06` vote rows (which have no autonomous community code) through the 5-digit INE code (province + municipality).

**2. Seat allocation** (`enr.official.DhondtCalculator`)
Implements the D'Hondt method as defined in the LOREG, including the 3% threshold on valid votes (candidacy votes plus blank votes) in each constituency. Quotients are compared by cross-multiplication on integers (`votesA * (seatsB + 1)` against `votesB * (seatsA + 1)`), so there is no floating-point error. Ties are resolved by total votes. The output matches the official result in all 52 provinces (350 of 350 seats).

**3. Simulation** (`enr.sim.ElectionNightSimulator`)
Generates the 19 snapshots described above. Each one gets a deterministic SHA-256 fingerprint, so a run can be reproduced and verified.

**4. Persistence** (`enr.db.SnapshotIngestor`)
Applies the Flyway migrations (`V1` schema, `V2` analytical views) and loads each snapshot in its own transaction with batched inserts. The load is idempotent: duplicates are discarded with `ON CONFLICT (sha256) DO NOTHING`.

**5. Analytics and export** (`enr.db.AnalyticsReport`, `enr.db.ReplayJsonExporter`)
`V2__analytics_views.sql` uses CTEs and window functions (`LAG()`, `ROW_NUMBER()`) to compute seat deltas, early-count bias, provincial swings and volatility by province. The result is exported to `docs/data/replay-2023.json`, which feeds the dashboard.

## Results

- **Election night vs. final count.** With 100% of the municipal files counted, the simulation closes at PP 136 and PSOE 122, in line with the figures on election night. PP's 137th seat in Madrid was decided five days later, once the overseas vote (CERA) was counted.
- **Rural-to-urban shift.** Turnout starts at 75.46% in the smallest municipalities (about 5% of the census) and ends at 70.41% once the large cities report. Over that range SUMAR gains 4.48 points of vote share and 12 seats (19 to 31). PP loses 1.69 points but gains 4 seats (132 to 136).
- **Late swings.** Barcelona, Madrid and Las Palmas account for the most seat changes. In the final stretch, Madrid and Barcelona move two seats from VOX to SUMAR and PP.
- **Ceuta and Melilla.** Each is a single-municipality province, so they only enter the national count once cumulative census passes about 55-60%.
## Running it locally

Requirements: Java 17+, Maven 3.9+, Docker and Docker Compose.

```bash
cp .env.example .env
docker compose up -d
mvn test
```

The official data is not included in the repository. Download the Congress archive (July 2023, by municipality) from the Ministry's portal and extract it into `data/official-2023/municipios/`, which is gitignored. Then run these classes in order, from your IDE or with `exec:java`:

1. `enr.official.DhondtCalculator`: checks the allocation against the official result (52 provinces, 350 seats).
2. `enr.db.SnapshotIngestor`: runs the migrations and loads the 19 snapshots.
3. `enr.db.AnalyticsReport`: applies the `V2` views and prints the analytics.
4. `enr.db.ReplayJsonExporter`: writes `docs/data/replay-2023.json`.
## Data source

Live scraping of the Ministry's results endpoints was blocked with HTTP 403 responses for automated clients. For that reason the project works from the official downloadable `.DAT` archives, which also makes every run reproducible offline.
 