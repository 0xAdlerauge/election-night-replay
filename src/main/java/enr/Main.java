package enr;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/**
 * Entry point for the M0 election-night snapshot collector.
 */
public class Main {

    private static final long MIN_SLEEP_SECONDS = 60;
    private static final long MAX_BACKOFF_SECONDS = 300;
    private static final long JITTER_RANGE_SECONDS = 15;

    private static volatile boolean running = true;

    public static void main(String[] args) {
        System.setProperty("java.util.logging.SimpleFormatter.format", "[%1$tF %1$tT] [%4$s] %5$s%6$s%n");
        Logger logger = setupLogger();

        Config config;
        try {
            config = Config.fromEnv();
        } catch (IllegalArgumentException e) {
            logger.severe("Configuration error: " + e.getMessage());
            System.exit(1);
            return;
        }

        try {
            Files.createDirectories(config.outDir());
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not create output directory: " + config.outDir(), e);
            System.exit(1);
            return;
        }

        Path lockPath = config.outDir().resolve("collector.lock");
        try (FileChannel lockChannel = FileChannel.open(lockPath,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = lockChannel.tryLock()) {

            if (lock == null) {
                logger.severe("Another collector instance is already running (lock held: " + lockPath + ")");
                System.exit(2);
                return;
            }

            runCollector(config, logger);

        } catch (IOException e) {
            logger.log(Level.SEVERE, "Fatal I/O error during startup or shutdown", e);
            System.exit(1);
        } finally {
            closeLogHandlers(logger);
        }
    }

    private static void runCollector(Config config, Logger logger) throws IOException {
        Fetcher fetcher = new Fetcher(config);
        SnapshotStore store = new SnapshotStore(config.outDir());

        Thread mainThread = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("Shutdown signal received. Stopping collector cleanly...");
            running = false;
            mainThread.interrupt();
        }, "shutdown-hook"));

        logger.info("Collector started | URL=" + config.url()
                + " | interval=" + config.interval().toSeconds() + "s"
                + " | outDir=" + config.outDir().toAbsolutePath());

        int consecutiveFailures = 0;

        while (running) {
            long sleepSeconds;
            try {
                FetchResult result = fetcher.fetch();
                SnapshotStore.SaveOutcome outcome = store.record(config.url(), result);

                if (result.status() == 200) {
                    consecutiveFailures = 0;
                    if ("saved".equals(outcome.action())) {
                        logger.info("SAVED snapshot | bytes=" + result.body().length
                                + " | sha256=" + outcome.sha256().substring(0, 12)
                                + " | file=" + outcome.filePath());
                    } else {
                        logger.info("DUPLICATE (no changes) | sha256=" + outcome.sha256().substring(0, 12));
                    }
                    sleepSeconds = nextNormalSleepSeconds(config.interval().toSeconds());
                } else {
                    consecutiveFailures++;
                    logger.warning("Non-200 HTTP response: status=" + result.status()
                            + " | consecutiveFailures=" + consecutiveFailures);
                    sleepSeconds = nextErrorSleepSeconds(result, consecutiveFailures);
                }
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                consecutiveFailures++;
                logger.log(Level.WARNING, "Fetch failed (attempt #" + consecutiveFailures + "): " + e.getMessage(), e);
                store.logNetworkError(Instant.now(), config.url(), e.getClass().getSimpleName() + ": " + e.getMessage());
                sleepSeconds = computeBackoffSeconds(consecutiveFailures);
            }

            if (!running) {
                break;
            }

            logger.info("Sleeping " + sleepSeconds + "s until next poll...");
            try {
                Thread.sleep(sleepSeconds * 1000L);
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
                Thread.currentThread().interrupt();
                break;
            }
        }

        logger.info("Collector stopped cleanly.");
    }

    private static long nextNormalSleepSeconds(long baseIntervalSeconds) {
        long jitter = ThreadLocalRandom.current().nextLong(-JITTER_RANGE_SECONDS, JITTER_RANGE_SECONDS + 1);
        return Math.max(MIN_SLEEP_SECONDS, baseIntervalSeconds + jitter);
    }

    private static long nextErrorSleepSeconds(FetchResult result, int consecutiveFailures) {
        if (result.status() == 429 || result.status() == 503) {
            OptionalLong retryAfter = parseRetryAfterSeconds(result.headers().get("retry-after"));
            if (retryAfter.isPresent()) {
                return Math.max(MIN_SLEEP_SECONDS, Math.min(MAX_BACKOFF_SECONDS, retryAfter.getAsLong()));
            }
        }
        return computeBackoffSeconds(consecutiveFailures);
    }

    private static long computeBackoffSeconds(int consecutiveFailures) {
        long exponential = MIN_SLEEP_SECONDS * (1L << Math.min(consecutiveFailures - 1, 3));
        long capped = Math.min(MAX_BACKOFF_SECONDS, exponential);
        long jitter = ThreadLocalRandom.current().nextLong(0, JITTER_RANGE_SECONDS + 1);
        return Math.min(MAX_BACKOFF_SECONDS, capped + jitter);
    }

    private static OptionalLong parseRetryAfterSeconds(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return OptionalLong.empty();
        }
        try {
            long seconds = Long.parseLong(headerValue.trim());
            return seconds > 0 ? OptionalLong.of(seconds) : OptionalLong.empty();
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    private static Logger setupLogger() {
        Logger logger = Logger.getLogger("enr.Collector");
        try {
            Files.createDirectories(Path.of("logs"));
            FileHandler fh = new FileHandler("logs/collector.log", true);
            fh.setFormatter(new SimpleFormatter());
            logger.addHandler(fh);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not open logs/collector.log; logging to console only", e);
        }
        return logger;
    }

    private static void closeLogHandlers(Logger logger) {
        for (Handler handler : logger.getHandlers()) {
            handler.flush();
            handler.close();
        }
    }
}