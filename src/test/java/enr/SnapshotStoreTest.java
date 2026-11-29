package enr;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotStoreTest {

    private static final URI TEST_URI = URI.create("https://example.org/election/home");

    @Test
    void savesSnapshotAndDeduplicatesIdenticalPayload(@TempDir Path tempDir) throws Exception {
        SnapshotStore store = new SnapshotStore(tempDir);
        FetchResult payload = sampleResult(200, "{\"counted\":15.5}");

        SnapshotStore.SaveOutcome first = store.record(TEST_URI, payload);
        assertEquals("saved", first.action());
        assertNotNull(first.filePath());
        assertTrue(Files.exists(first.filePath()));

        Path metaPath = Path.of(first.filePath().toString().replace(".gz", ".meta.json"));
        assertTrue(Files.exists(metaPath));

        SnapshotStore.SaveOutcome second = store.record(TEST_URI, payload);
        assertEquals("duplicate", second.action());
        assertNull(second.filePath());
        assertEquals(first.sha256(), second.sha256());
    }

    @Test
    void persistsLastHashAcrossRestarts(@TempDir Path tempDir) throws Exception {
        SnapshotStore beforeRestart = new SnapshotStore(tempDir);
        assertEquals("saved", beforeRestart.record(TEST_URI, sampleResult(200, "{\"v\":1}")).action());

        SnapshotStore afterRestart = new SnapshotStore(tempDir);
        assertEquals("duplicate", afterRestart.record(TEST_URI, sampleResult(200, "{\"v\":1}")).action());
        assertEquals("saved", afterRestart.record(TEST_URI, sampleResult(200, "{\"v\":2}")).action());
    }

    @Test
    void doesNotSaveFileOnNon200Status(@TempDir Path tempDir) throws Exception {
        SnapshotStore store = new SnapshotStore(tempDir);
        SnapshotStore.SaveOutcome outcome = store.record(TEST_URI, sampleResult(403, "Forbidden"));

        assertEquals("error_status", outcome.action());
        assertNull(outcome.filePath());
        assertNull(outcome.sha256());

        String logContent = Files.readString(tempDir.resolve("capture-log.jsonl"), StandardCharsets.UTF_8);
        assertTrue(logContent.contains("\"status\":403"));
        assertTrue(logContent.contains("\"action\":\"error_status\""));
    }

    private static FetchResult sampleResult(int status, String body) {
        Instant now = Instant.parse("2026-11-29T20:15:00Z");
        return new FetchResult(
                now,
                now.plusMillis(120),
                status,
                Map.of("content-type", "application/json"),
                body.getBytes(StandardCharsets.UTF_8)
        );
    }
}
