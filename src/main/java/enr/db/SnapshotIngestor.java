package enr.db;

import enr.official.OfficialDatParser;
import enr.official.OfficialModels.OfficialDataset;
import enr.official.OfficialModels.PartyRecord;
import enr.sim.ElectionNightSimulator;
import enr.sim.ElectionNightSimulator.SimulatedSnapshot;
import enr.sim.ElectionNightSimulator.TerritorySnapshot;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Idempotently ingests simulated or real election snapshots into PostgreSQL
 * using per-snapshot transactions, SHA-256 deduplication, and JDBC batch inserts.
 */
public class SnapshotIngestor {

    private static final Map<String, String> PARTY_COLORS = Map.ofEntries(
            Map.entry("PP", "#0055A5"),
            Map.entry("PSOE", "#E30613"),
            Map.entry("VOX", "#63BE21"),
            Map.entry("SUMAR", "#E51C55"),
            Map.entry("ERC", "#FFB232"),
            Map.entry("JxCAT - JUNTS", "#00C3B2"),
            Map.entry("EH Bildu", "#B5CF18"),
            Map.entry("EAJ-PNV", "#008000"),
            Map.entry("B.N.G.", "#76B3DD"),
            Map.entry("CCa", "#FFD700"),
            Map.entry("U.P.N.", "#2A52BE")
    );

    public record IngestSummary(int ingestedSnapshots, int skippedDuplicates, int progressRows, int resultRows) {
    }

    public IngestSummary ingest(
            Connection conn,
            List<SimulatedSnapshot> snapshots,
            Map<String, PartyRecord> partiesByCode
    ) throws SQLException {
        Map<String, Integer> territoryIds = new HashMap<>();
        Map<String, Integer> partyIds = new HashMap<>();

        int ingested = 0;
        int skipped = 0;
        int progressRows = 0;
        int resultRows = 0;

        boolean previousAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);

        try {
            for (SimulatedSnapshot snapshot : snapshots) {
                Long snapshotId = insertSnapshotIfAbsent(conn, snapshot);
                if (snapshotId == null) {
                    conn.commit();
                    skipped++;
                    continue;
                }

                // Ensure all territories and parties exist before batch inserts
                for (TerritorySnapshot t : snapshot.territories()) {
                    if (!territoryIds.containsKey(t.code())) {
                        territoryIds.put(t.code(), upsertTerritory(conn, t));
                    }
                    for (String partyCode : t.votesByNationalParty().keySet()) {
                        if (!partyIds.containsKey(partyCode)) {
                            partyIds.put(partyCode, upsertParty(conn, partyCode, partiesByCode.get(partyCode)));
                        }
                    }
                }

                progressRows += batchInsertCountProgress(conn, snapshotId, snapshot.territories(), territoryIds);
                resultRows += batchInsertResults(conn, snapshotId, snapshot.territories(), territoryIds, partyIds);

                conn.commit();
                ingested++;
            }
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(previousAutoCommit);
        }

        return new IngestSummary(ingested, skipped, progressRows, resultRows);
    }

    private Long insertSnapshotIfAbsent(Connection conn, SimulatedSnapshot s) throws SQLException {
        String sql = """
                INSERT INTO snapshot (election_code, source_url, captured_at, sha256, raw_bytes)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (sha256) DO NOTHING
                RETURNING id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, s.electionCode());
            ps.setString(2, s.sourceUrl());
            ps.setObject(3, OffsetDateTime.ofInstant(s.capturedAt(), ZoneOffset.UTC));
            ps.setString(4, s.sha256());
            ps.setInt(5, s.rawBytes());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private int upsertTerritory(Connection conn, TerritorySnapshot t) throws SQLException {
        String sql = """
                INSERT INTO territory (code, name, level, parent_code, total_seats)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (code) DO UPDATE
                    SET name = EXCLUDED.name,
                        total_seats = EXCLUDED.total_seats
                RETURNING id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, t.code());
            ps.setString(2, t.name());
            ps.setString(3, t.level());
            ps.setString(4, t.parentCode());
            ps.setInt(5, t.totalSeats());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private int upsertParty(Connection conn, String partyCode, PartyRecord record) throws SQLException {
        String shortName = record != null && !record.shortName().isBlank() ? record.shortName() : partyCode;
        String fullName = record != null ? record.fullName() : null;
        String colorHex = PARTY_COLORS.get(shortName);

        String sql = """
                INSERT INTO party (code, short_name, full_name, color_hex)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (code) DO UPDATE
                    SET short_name = EXCLUDED.short_name,
                        full_name = EXCLUDED.full_name,
                        color_hex = COALESCE(EXCLUDED.color_hex, party.color_hex)
                RETURNING id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, partyCode);
            ps.setString(2, shortName);
            ps.setString(3, fullName);
            ps.setString(4, colorHex);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private int batchInsertCountProgress(
            Connection conn,
            long snapshotId,
            List<TerritorySnapshot> territories,
            Map<String, Integer> territoryIds
    ) throws SQLException {
        String sql = """
                INSERT INTO count_progress
                    (snapshot_id, territory_id, census, counted_pct, turnout_pct, valid_votes, blank_votes, null_votes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (snapshot_id, territory_id) DO NOTHING
                """;
        int rows = 0;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (TerritorySnapshot t : territories) {
                ps.setLong(1, snapshotId);
                ps.setInt(2, territoryIds.get(t.code()));
                ps.setLong(3, t.totalCensus());
                ps.setBigDecimal(4, t.countedPct());
                ps.setBigDecimal(5, t.turnoutPct());
                ps.setLong(6, t.validVotes());
                ps.setLong(7, t.blankVotes());
                ps.setLong(8, t.nullVotes());
                ps.addBatch();
                rows++;
            }
            ps.executeBatch();
        }
        return rows;
    }

    private int batchInsertResults(
            Connection conn,
            long snapshotId,
            List<TerritorySnapshot> territories,
            Map<String, Integer> territoryIds,
            Map<String, Integer> partyIds
    ) throws SQLException {
        String sql = """
                INSERT INTO result (snapshot_id, territory_id, party_id, votes, vote_pct, seats)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (snapshot_id, territory_id, party_id) DO NOTHING
                """;
        int rows = 0;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (TerritorySnapshot t : territories) {
                int territoryId = territoryIds.get(t.code());
                for (Map.Entry<String, Long> entry : t.votesByNationalParty().entrySet()) {
                    long votes = entry.getValue();
                    int seats = t.seatsByNationalParty().getOrDefault(entry.getKey(), 0);
                    if (votes <= 0 && seats <= 0) {
                        continue;
                    }
                    ps.setLong(1, snapshotId);
                    ps.setInt(2, territoryId);
                    ps.setInt(3, partyIds.get(entry.getKey()));
                    ps.setLong(4, votes);
                    ps.setBigDecimal(5, votePct(votes, t.validVotes()));
                    ps.setInt(6, seats);
                    ps.addBatch();
                    rows++;
                }
            }
            ps.executeBatch();
        }
        return rows;
    }

    private static BigDecimal votePct(long votes, long validVotes) {
        if (validVotes <= 0 || votes <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal value = BigDecimal.valueOf(votes)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(validVotes), 2, RoundingMode.HALF_UP);
        return value.compareTo(BigDecimal.valueOf(100)) > 0
                ? BigDecimal.valueOf(100).setScale(2, RoundingMode.HALF_UP)
                : value;
    }

    private static Map<String, String> loadConfig() throws IOException {
        Map<String, String> values = new HashMap<>();
        Path dotenv = Path.of(".env");
        if (Files.exists(dotenv)) {
            for (String line : Files.readAllLines(dotenv, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int eq = trimmed.indexOf('=');
                if (eq > 0) {
                    values.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
                }
            }
        }
        values.putAll(System.getenv());
        return values;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = loadConfig();
        String host = env.getOrDefault("ENR_DB_HOST", "localhost");
        String port = env.getOrDefault("ENR_DB_PORT", "5433");
        String db = env.get("POSTGRES_DB");
        String user = env.get("POSTGRES_USER");
        String password = env.get("POSTGRES_PASSWORD");
        String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + db;

        DbMigrator.migrate(jdbcUrl, user, password);

        OfficialDataset ds = new OfficialDatParser("022307.DAT")
                .parseDirectory(Path.of("data/official-2023/municipios"));
        List<SimulatedSnapshot> cuts = new ElectionNightSimulator()
                .simulate(ds, "2023-07-CONGRESS-SIM");

        long startMs = System.currentTimeMillis();
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            IngestSummary summary = new SnapshotIngestor().ingest(conn, cuts, ds.partiesByCode());
            long elapsedMs = System.currentTimeMillis() - startMs;
            System.out.printf("Ingest finished in %d ms | ingested=%d | skipped=%d | progressRows=%d | resultRows=%d%n",
                    elapsedMs,
                    summary.ingestedSnapshots(),
                    summary.skippedDuplicates(),
                    summary.progressRows(),
                    summary.resultRows());
        }
    }
}