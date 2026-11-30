# Election Night Replay: Spain 2023 Congress (23J)

[![Java CI](https://github.com/0xAdlerauge/election-night-replay/actions/workflows/ci.yml/badge.svg)](https://github.com/0xAdlerauge/election-night-replay/actions/workflows/ci.yml)

An analytical pipeline and interactive replay built around the **23 July 2023 Spanish general election (Congress of Deputies)**. It uses the official fixed-width `.DAT` datasets published by the Ministry of the Interior (`ISO-8859-1`), an exact LOREG D'Hondt seat allocator, PostgreSQL with Flyway migrations, and a static dashboard on GitHub Pages.

**Live replay:** https://0xadlerauge.github.io/election-night-replay/

> **Important:** the replay is a *simulation*. The public archives contain the final tallies, not timestamped live cuts. See [Modelling assumption](#modelling-assumption).

---

## Architecture and pipeline

1. **Fixed-width parser** (`enr.official.OfficialDatParser`)
    - Reads the official `03`, `05`, `06`, `07` and `08` files (`ISO-8859-1`) for **8,131 municipalities** and **52 provinces**.
    - Skips summary district `99` to avoid counting multi-district cities twice.
    - Matches the `06` vote rows (which have no autonomous-community code) through the 5-digit INE code (`province + municipality`).
2. **Exact D'Hondt allocator** (`enr.official.DhondtCalculator`)
    - Applies the LOREG **3% threshold** on valid votes (candidacy votes plus blank votes) in each constituency.
    - Compares quotients with cross-multiplied integers (`votesA * (seatsB + 1)` vs `votesB * (seatsA + 1)`), so there is no floating-point error. Ties are resolved by total votes.
    - Verified against the official result in **52/52 provinces (350/350 seats)**.
3. **Census-ordered simulator** (`enr.sim.ElectionNightSimulator`)
    - Generates **19 progressive snapshots**, from about 5% to 100% of the census counted.
    - Each snapshot has a deterministic `SHA-256` fingerprint, so a run can be reproduced and verified.
4. **Idempotent PostgreSQL ingestor** (`enr.db.SnapshotIngestor`)
    - Runs the Flyway migrations (`V1` schema, `V2` analytical views).
    - Deduplicates snapshots with `ON CONFLICT (sha256) DO NOTHING` and loads each snapshot in its own transaction with batched inserts.
5. **SQL analytics and static export** (`enr.db.AnalyticsReport`, `enr.db.ReplayJsonExporter`)
    - `V2__analytics_views.sql` uses CTEs and window functions (`LAG()`, `ROW_NUMBER()`) for seat deltas, early-count bias, provincial swings and volatility by province.
    - The result is exported to `docs/data/replay-2023.json`, which feeds the dashboard.

---

## Modelling assumption

The snapshots are **not** real election-night cuts. The simulator orders municipalities from the smallest to the largest census, which **assumes** that small municipalities report before large urban centres. This ordering has **not** been validated against the actual reporting order of the night. Every "rural-to-urban" result below depends on that assumption.

---

## Findings (under the census-ordered model)

- **Closing count.** Processing 100% of the municipal files gives **PP 136 / PSOE 122**. The municipal-level files do not include the overseas (CERA) vote, and PP's 137th seat in Madrid was only settled after that vote was counted. Please check the CERA point against the official sources before relying on it.
- **Rural-to-urban shift.** Turnout starts at **75.46%** among the smallest municipalities (about 5% of the census) and ends at **70.41%** once the large cities are included. **SUMAR** gains **+4.48 percentage points** and **+12 seats** (19 → 31). **PP** loses **1.69 points** of vote share but gains **+4 seats** (132 → 136).
- **Late swings.** Barcelona, Madrid and Las Palmas account for the most seat changes. In the final stretch, Madrid and Barcelona move two seats from **VOX** to **SUMAR** and **PP**.
- **Single-municipality provinces.** Ceuta and Melilla only enter the national count once the cumulative census passes roughly 55-60%.

These are descriptive results from a simulation, not a forecast and not an official figure.

---

## Quickstart

**Prerequisites:** Java 17+, Maven 3.9+, Docker and Docker Compose.

**1. Start PostgreSQL**

```bash
cp .env.example .env
docker compose up -d
```

**2. Run the unit tests**

```bash
mvn test
```

**3. Download the official 2023 data** (not included in the repository)

- Portal: Ministry of the Interior, Infoelectoral download area: https://infoelectoral.interior.gob.es/es/elecciones-celebradas/area-de-descargas/
- Choose the July 2023 Congress archive with data by municipality and download the `.zip`.
- Extract the `.DAT` files into `data/official-2023/municipios/` (this folder is gitignored).

**4. Run the pipeline** from your IDE (or with `mvn exec:java -Dexec.mainClass=<class>` if configured), in this order:

1. `enr.official.DhondtCalculator` checks the allocation (52 provinces, 350 seats).
2. `enr.db.SnapshotIngestor` migrates the database and loads the 19 snapshots.
3. `enr.db.AnalyticsReport` applies the `V2` views and prints the analytics.
4. `enr.db.ReplayJsonExporter` writes `docs/data/replay-2023.json`.

---

## Data source and scraping note

The Ministry's live results endpoints returned HTTP 403 challenges to automated clients. This project does **not** try to bypass them. It works only from the official downloadable archives, which also makes every run reproducible offline.

---

## Limitations

- The replay is synthetic (see [Modelling assumption](#modelling-assumption)); no live capture was performed.
- The pipeline is run class by class, not with a single command.
- Only the Congress of Deputies is covered, and only the municipal-level files.

---

## License and data attribution

- **Source code:** MIT License (see `LICENSE`).
- **Electoral data:** official public-sector information from the *Ministerio del Interior* (Government of Spain), Infoelectoral. Reuse is subject to the terms published by the Ministry on its portal (see also Spanish Law 37/2007 on the reuse of public-sector information). The source is attributed and the official figures are not altered. The raw data files are not redistributed in this repository.