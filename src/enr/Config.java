package enr;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Collector configuration loaded and validated from environment variables.
 */
public record Config(URI url, Duration interval, Path outDir, String userAgent) {

    private static final long MIN_INTERVAL_SECONDS = 60;
    private static final long DEFAULT_INTERVAL_SECONDS = 90;
    private static final String DEFAULT_OUT_DIR = "data";

    public static Config fromEnv() {
        String rawUrl = System.getenv("ENR_URL");
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Missing required environment variable: ENR_URL");
        }

        URI uri = URI.create(rawUrl.trim());
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) || uri.getHost() == null) {
            throw new IllegalArgumentException("ENR_URL must be a valid http/https URL: " + rawUrl);
        }

        String contact = System.getenv("ENR_CONTACT");
        if (contact == null || contact.isBlank()) {
            throw new IllegalArgumentException("Missing required environment variable: ENR_CONTACT");
        }
        String userAgent = "election-night-replay/0.1 (student portfolio; contact: " + contact.trim() + ")";

        long intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        String rawInterval = System.getenv("ENR_INTERVAL_SECONDS");
        if (rawInterval != null && !rawInterval.isBlank()) {
            try {
                intervalSeconds = Long.parseLong(rawInterval.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("ENR_INTERVAL_SECONDS must be an integer: " + rawInterval, e);
            }
        }
        if (intervalSeconds < MIN_INTERVAL_SECONDS) {
            throw new IllegalArgumentException(
                    "ENR_INTERVAL_SECONDS must be at least " + MIN_INTERVAL_SECONDS + " seconds (got " + intervalSeconds + ")");
        }

        String rawOutDir = System.getenv("ENR_OUT_DIR");
        Path outDir = (rawOutDir == null || rawOutDir.isBlank())
                ? Path.of(DEFAULT_OUT_DIR)
                : Path.of(rawOutDir.trim());

        return new Config(uri, Duration.ofSeconds(intervalSeconds), outDir, userAgent);
    }
}
