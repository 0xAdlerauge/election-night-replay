package enr.db;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Exports PostgreSQL analytical views (V2) into a self-contained UTF-8 JSON dataset
 * under docs/data/ for the static GitHub Pages Election Night Replay dashboard.
 */
public class ReplayJsonExporter {

    private static final String ELECTION_CODE = "2023-07-CONGRESS-SIM";
    private static final Path OUTPUT_FILE = Path.of("docs/data/replay-2023.json");

    private static final Map<String, String> FALLBACK_COLORS = Map.of(
            "CUP-PR", "#FACC15",
            "NC-bc", "#84CC16"
    );

    private record PartyPoint(
            String code,
            String name,
            String color,
            long votes,
            double votePct,
            int seats,
            int seatDelta
    ) {
    }

    private record SwingEvent(
            String province,
            double provinceCountedPct,
            String party,
            int prevSeats,
            int newSeats,
            int delta
    ) {
    }

    private static final class CutData {
        final int cutNumber;
        final String capturedAt;
        final double countedPct;
        final double turnoutPct;
        final List<PartyPoint> parties = new ArrayList<>();
        final List<SwingEvent> swings = new ArrayList<>();

        CutData(int cutNumber, String capturedAt, double countedPct, double turnoutPct) {
            this.cutNumber = cutNumber;
            this.capturedAt = capturedAt;
            this.countedPct = countedPct;
            this.turnoutPct = turnoutPct;
        }
    }

    private record BiasRow(
            String party,
            double earlyVotePct,
            double finalVotePct,
            double votePctShift,
            int earlySeats,
            int finalSeats,
            int seatShift
    ) {
    }

    private record VolatilityRow(
            String province,
            int totalSeats,
            int swingCuts,
            int seatsFlipped,
            double flipsPerSeat
    ) {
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

        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            Map<Integer, CutData> cuts = loadTimeline(conn);
            attachSwings(conn, cuts);
            List<BiasRow> biasRows = loadEarlyBias(conn);
            List<VolatilityRow> volatileProvinces = loadVolatility(conn);

            String json = renderJson(cuts.values(), biasRows, volatileProvinces);
            Files.createDirectories(OUTPUT_FILE.getParent());
            Files.writeString(OUTPUT_FILE, json, StandardCharsets.UTF_8);

            System.out.printf("Exported %s (%d cuts, %d bytes)%n",
                    OUTPUT_FILE, cuts.size(), json.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    private static Map<Integer, CutData> loadTimeline(Connection conn) throws SQLException {
        Map<Integer, CutData> cuts = new LinkedHashMap<>();
        String sql = """
                SELECT tl.cut_number, tl.captured_at, tl.counted_pct, tl.turnout_pct,
                       tl.party_code, tl.party, tl.color_hex, tl.votes, tl.vote_pct,
                       tl.seats, tl.seat_delta
                FROM v_national_seat_timeline tl
                WHERE tl.election_code = ?
                  AND tl.party_code IN (
                      SELECT party_code FROM v_early_count_bias WHERE election_code = ?
                  )
                ORDER BY tl.cut_number, tl.seats DESC, tl.votes DESC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            ps.setString(2, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int cutNum = rs.getInt("cut_number");
                    CutData cut = cuts.computeIfAbsent(cutNum, k -> {
                        try {
                            OffsetDateTime ts = rs.getObject("captured_at", OffsetDateTime.class);
                            return new CutData(
                                    cutNum,
                                    ts.toInstant().toString(),
                                    rs.getDouble("counted_pct"),
                                    rs.getDouble("turnout_pct")
                            );
                        } catch (SQLException e) {
                            throw new RuntimeException(e);
                        }
                    });
                    String name = rs.getString("party");
                    String color = rs.getString("color_hex");
                    if (color == null || color.isBlank()) {
                        color = FALLBACK_COLORS.getOrDefault(name, "#94A3B8");
                    }
                    int seatDelta = rs.getObject("seat_delta") != null ? rs.getInt("seat_delta") : 0;
                    cut.parties.add(new PartyPoint(
                            rs.getString("party_code"),
                            name,
                            color,
                            rs.getLong("votes"),
                            rs.getDouble("vote_pct"),
                            rs.getInt("seats"),
                            seatDelta
                    ));
                }
            }
        }
        return cuts;
    }

    private static void attachSwings(Connection conn, Map<Integer, CutData> cuts) throws SQLException {
        String sql = """
                SELECT cut_number, province_name, province_counted_pct, party,
                       prev_seats, new_seats, seat_delta
                FROM v_province_seat_swings
                WHERE election_code = ?
                ORDER BY cut_number, province_name, seat_delta DESC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    CutData cut = cuts.get(rs.getInt("cut_number"));
                    if (cut != null) {
                        cut.swings.add(new SwingEvent(
                                rs.getString("province_name"),
                                rs.getDouble("province_counted_pct"),
                                rs.getString("party"),
                                rs.getInt("prev_seats"),
                                rs.getInt("new_seats"),
                                rs.getInt("seat_delta")
                        ));
                    }
                }
            }
        }
    }

    private static List<BiasRow> loadEarlyBias(Connection conn) throws SQLException {
        List<BiasRow> rows = new ArrayList<>();
        String sql = """
                SELECT party, early_vote_pct, final_vote_pct, vote_pct_shift,
                       early_seats, final_seats, seat_shift
                FROM v_early_count_bias
                WHERE election_code = ?
                ORDER BY final_seats DESC, final_votes DESC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new BiasRow(
                            rs.getString("party"),
                            rs.getDouble("early_vote_pct"),
                            rs.getDouble("final_vote_pct"),
                            rs.getDouble("vote_pct_shift"),
                            rs.getInt("early_seats"),
                            rs.getInt("final_seats"),
                            rs.getInt("seat_shift")
                    ));
                }
            }
        }
        return rows;
    }

    private static List<VolatilityRow> loadVolatility(Connection conn) throws SQLException {
        List<VolatilityRow> rows = new ArrayList<>();
        String sql = """
                SELECT province_name, total_seats, active_swing_cuts, seats_flipped, flips_per_seat
                FROM v_province_volatility
                WHERE election_code = ?
                ORDER BY seats_flipped DESC, active_swing_cuts DESC, province_name
                LIMIT 12
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new VolatilityRow(
                            rs.getString("province_name"),
                            rs.getInt("total_seats"),
                            rs.getInt("active_swing_cuts"),
                            rs.getInt("seats_flipped"),
                            rs.getDouble("flips_per_seat")
                    ));
                }
            }
        }
        return rows;
    }

    private static String renderJson(
            Collection<CutData> cuts,
            List<BiasRow> biasRows,
            List<VolatilityRow> volatileProvinces
    ) {
        StringBuilder sb = new StringBuilder(32_768);
        sb.append("{\n");
        sb.append("  \"electionCode\": ").append(jsonStr(ELECTION_CODE)).append(",\n");
        sb.append("  \"generatedAt\": ").append(jsonStr(Instant.now().toString())).append(",\n");

        sb.append("  \"cuts\": [\n");
        int cutIdx = 0;
        for (CutData c : cuts) {
            sb.append("    {\n");
            sb.append("      \"cutNumber\": ").append(c.cutNumber).append(",\n");
            sb.append("      \"capturedAt\": ").append(jsonStr(c.capturedAt)).append(",\n");
            sb.append("      \"countedPct\": ").append(num(c.countedPct)).append(",\n");
            sb.append("      \"turnoutPct\": ").append(num(c.turnoutPct)).append(",\n");

            sb.append("      \"parties\": [\n");
            for (int i = 0; i < c.parties.size(); i++) {
                PartyPoint p = c.parties.get(i);
                sb.append("        {")
                        .append("\"code\":").append(jsonStr(p.code())).append(',')
                        .append("\"name\":").append(jsonStr(p.name())).append(',')
                        .append("\"color\":").append(jsonStr(p.color())).append(',')
                        .append("\"votes\":").append(p.votes()).append(',')
                        .append("\"votePct\":").append(num(p.votePct())).append(',')
                        .append("\"seats\":").append(p.seats()).append(',')
                        .append("\"seatDelta\":").append(p.seatDelta())
                        .append('}').append(i + 1 < c.parties.size() ? "," : "").append('\n');
            }
            sb.append("      ],\n");

            sb.append("      \"swings\": [\n");
            for (int i = 0; i < c.swings.size(); i++) {
                SwingEvent sw = c.swings.get(i);
                sb.append("        {")
                        .append("\"province\":").append(jsonStr(sw.province())).append(',')
                        .append("\"provinceCountedPct\":").append(num(sw.provinceCountedPct())).append(',')
                        .append("\"party\":").append(jsonStr(sw.party())).append(',')
                        .append("\"prevSeats\":").append(sw.prevSeats()).append(',')
                        .append("\"newSeats\":").append(sw.newSeats()).append(',')
                        .append("\"delta\":").append(sw.delta())
                        .append('}').append(i + 1 < c.swings.size() ? "," : "").append('\n');
            }
            sb.append("      ]\n");
            sb.append("    }").append(++cutIdx < cuts.size() ? "," : "").append('\n');
        }
        sb.append("  ],\n");

        sb.append("  \"earlyBias\": [\n");
        for (int i = 0; i < biasRows.size(); i++) {
            BiasRow b = biasRows.get(i);
            sb.append("    {")
                    .append("\"party\":").append(jsonStr(b.party())).append(',')
                    .append("\"earlyVotePct\":").append(num(b.earlyVotePct())).append(',')
                    .append("\"finalVotePct\":").append(num(b.finalVotePct())).append(',')
                    .append("\"votePctShift\":").append(num(b.votePctShift())).append(',')
                    .append("\"earlySeats\":").append(b.earlySeats()).append(',')
                    .append("\"finalSeats\":").append(b.finalSeats()).append(',')
                    .append("\"seatShift\":").append(b.seatShift())
                    .append('}').append(i + 1 < biasRows.size() ? "," : "").append('\n');
        }
        sb.append("  ],\n");

        sb.append("  \"volatileProvinces\": [\n");
        for (int i = 0; i < volatileProvinces.size(); i++) {
            VolatilityRow v = volatileProvinces.get(i);
            sb.append("    {")
                    .append("\"province\":").append(jsonStr(v.province())).append(',')
                    .append("\"totalSeats\":").append(v.totalSeats()).append(',')
                    .append("\"swingCuts\":").append(v.swingCuts()).append(',')
                    .append("\"seatsFlipped\":").append(v.seatsFlipped()).append(',')
                    .append("\"flipsPerSeat\":").append(num(v.flipsPerSeat()))
                    .append('}').append(i + 1 < volatileProvinces.size() ? "," : "").append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String num(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String jsonStr(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(ch);
            }
        }
        out.append('"');
        return out.toString();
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
}