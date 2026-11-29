package enr.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Applies versioned Flyway SQL migrations against PostgreSQL.
 */
public class DbMigrator {

    public static void main(String[] args) throws IOException {
        Map<String, String> env = loadConfig();

        String host = env.getOrDefault("ENR_DB_HOST", "localhost");
        String port = env.getOrDefault("ENR_DB_PORT", "5433");
        String db = require(env, "POSTGRES_DB");
        String user = require(env, "POSTGRES_USER");
        String password = require(env, "POSTGRES_PASSWORD");

        String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + db;
        MigrateResult result = migrate(jdbcUrl, user, password);

        System.out.printf("Flyway finished | migrationsExecuted=%d | targetSchemaVersion=%s%n",
                result.migrationsExecuted, result.targetSchemaVersion);
    }

    public static MigrateResult migrate(String jdbcUrl, String user, String password) {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, user, password)
                .locations("classpath:db/migration")
                .load();
        return flyway.migrate();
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
        // Real environment variables always override .env
        values.putAll(System.getenv());
        return values;
    }

    private static String require(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required DB configuration variable: " + key);
        }
        return value;
    }
}
