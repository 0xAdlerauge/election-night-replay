package enr.db;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.HashMap;
import java.util.Map;

/**
 * Applies pending Flyway migrations (including V2 analytics views) and prints
 * key SQL-driven election night insights from PostgreSQL.
 */
public class AnalyticsReport {

    private static final String ELECTION_CODE = "2023-07-CONGRESS-SIM";

    public static void main(String[] args) throws Exception {
        Map<String, String> env = loadConfig();
        String host = env.getOrDefault("ENR_DB_HOST", "localhost");
        String port = env.getOrDefault("ENR_DB_PORT", "5433");
        String db = env.get("POSTGRES_DB");
        String user = env.get("POSTGRES_USER");
        String password = env.get("POSTGRES_PASSWORD");
        String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + db;

        // Auto-applies V2__analytics_views.sql if not yet migrated
        DbMigrator.migrate(jdbcUrl, user, password);

        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            printEarlyCountBias(conn);
            printMostVolatileProvinces(conn);
            printLateNightSwings(conn);
        }
    }

    private static void printEarlyCountBias(Connection conn) throws SQLException {
        System.out.println("\n=== 1. EARLY-COUNT BIAS (5% RURAL CUT vs 100% FINAL) ===");
        System.out.printf("%-15s | %7s | %7s | %7s | %5s | %5s | %6s%n",
                "Party", "5% Vote", "Final %", "Shift", "Early", "Final", "Delta");
        System.out.println("----------------+---------+---------+---------+-------+-------+-------");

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
                    System.out.printf("%-15s | %6.2f%% | %6.2f%% | %+6.2f | %5d | %5d | %+5d%n",
                            rs.getString("party"),
                            rs.getDouble("early_vote_pct"),
                            rs.getDouble("final_vote_pct"),
                            rs.getDouble("vote_pct_shift"),
                            rs.getInt("early_seats"),
                            rs.getInt("final_seats"),
                            rs.getInt("seat_shift"));
                }
            }
        }
    }

    private static void printMostVolatileProvinces(Connection conn) throws SQLException {
        System.out.println("\n=== 2. TOP 10 MOST VOLATILE PROVINCES (SEAT FLIPS) ===");
        System.out.printf("%-22s | %5s | %10s | %12s | %10s%n",
                "Province", "Seats", "Swing Cuts", "Seats Flipped", "Flips/Seat");
        System.out.println("-----------------------+-------+------------+--------------+-----------");

        String sql = """
                SELECT province_name, total_seats, active_swing_cuts, seats_flipped, flips_per_seat
                FROM v_province_volatility
                WHERE election_code = ?
                ORDER BY seats_flipped DESC, active_swing_cuts DESC, province_name
                LIMIT 10
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    System.out.printf("%-22s | %5d | %10d | %12d | %10.2f%n",
                            rs.getString("province_name"),
                            rs.getInt("total_seats"),
                            rs.getInt("active_swing_cuts"),
                            rs.getInt("seats_flipped"),
                            rs.getDouble("flips_per_seat"));
                }
            }
        }
    }

    private static void printLateNightSwings(Connection conn) throws SQLException {
        System.out.println("\n=== 3. LATE-NIGHT DECISIVE SEAT SWINGS (CUT >= 15, >=75% COUNTED) ===");
        System.out.printf("%-4s | %-20s | %7s | %-15s | %5s -> %-5s (%s)%n",
                "Cut", "Province", "Prov %", "Party", "Prev", "New", "Delta");
        System.out.println("-----+----------------------+---------+-----------------+---------------------");

        String sql = """
                SELECT cut_number, province_name, province_counted_pct, party,
                       prev_seats, new_seats, seat_delta
                FROM v_province_seat_swings
                WHERE election_code = ?
                  AND cut_number >= 15
                ORDER BY cut_number, province_name, seat_delta DESC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ELECTION_CODE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    System.out.printf("#%-3d | %-20s | %6.2f%% | %-15s | %5d -> %-5d (%+d)%n",
                            rs.getInt("cut_number"),
                            rs.getString("province_name"),
                            rs.getDouble("province_counted_pct"),
                            rs.getString("party"),
                            rs.getInt("prev_seats"),
                            rs.getInt("new_seats"),
                            rs.getInt("seat_delta"));
                }
            }
        }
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