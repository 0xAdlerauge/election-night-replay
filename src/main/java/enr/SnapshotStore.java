package enr;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Persists raw HTTP snapshots immutably as gzip files with SHA-256 deduplication,
 * JSON metadata sidecars, and an append-only audit log.
 */
public class SnapshotStore {

    private static final DateTimeFormatter DATE_DIR_FMT =
            DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter FILE_TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    public record SaveOutcome(String action, String sha256, Path filePath) {}

    private final Path outDir;
    private final Path rawDir;
    private final Path captureLogPath;
    private final Path lastHashPath;
    private String lastHash;

    public SnapshotStore(Path outDir) throws IOException {
        this.outDir = outDir;
        this.rawDir = outDir.resolve("raw");
        this.captureLogPath = outDir.resolve("capture-log.jsonl");
        this.lastHashPath = outDir.resolve("last_hash.txt");

        Files.createDirectories(rawDir);
        if (Files.exists(lastHashPath)) {
            String stored = Files.readString(lastHashPath, StandardCharsets.UTF_8).trim();
            if (!stored.isEmpty()) {
                this.lastHash = stored;
            }
        }
    }

    public SaveOutcome record(URI url, FetchResult result) throws IOException {
        if (result.status() != 200) {
            appendCaptureLog(result.receivedAt(), url, result.status(), "error_status", null, result.body().length, null, null);
            return new SaveOutcome("error_status", null, null);
        }

        String sha256 = sha256Hex(result.body());
        if (sha256.equals(lastHash)) {
            appendCaptureLog(result.receivedAt(), url, result.status(), "duplicate", sha256, result.body().length, null, null);
            return new SaveOutcome("duplicate", sha256, null);
        }

        Path dayDir = rawDir.resolve(DATE_DIR_FMT.format(result.receivedAt()));
        Files.createDirectories(dayDir);

        String stem = FILE_TS_FMT.format(result.receivedAt()) + "_" + sha256.substring(0, 8);
        Path gzPath = dayDir.resolve(stem + ".gz");
        Path gzTmp = dayDir.resolve(stem + ".gz.tmp");

        try (OutputStream fos = Files.newOutputStream(gzTmp);
             GZIPOutputStream gzos = new GZIPOutputStream(fos)) {
            gzos.write(result.body());
        }
        atomicMove(gzTmp, gzPath);
        long gzBytes = Files.size(gzPath);

        Path metaPath = dayDir.resolve(stem + ".meta.json");
        Path metaTmp = dayDir.resolve(stem + ".meta.json.tmp");
        String metaJson = buildMetaJson(url, result, sha256, gzBytes);
        Files.writeString(metaTmp, metaJson, StandardCharsets.UTF_8);
        atomicMove(metaTmp, metaPath);

        Path hashTmp = outDir.resolve("last_hash.txt.tmp");
        Files.writeString(hashTmp, sha256 + System.lineSeparator(), StandardCharsets.UTF_8);
        atomicMove(hashTmp, lastHashPath);
        this.lastHash = sha256;

        String relativeFile = outDir.relativize(gzPath).toString().replace('\\', '/');
        appendCaptureLog(result.receivedAt(), url, result.status(), "saved", sha256, result.body().length, relativeFile, null);
        return new SaveOutcome("saved", sha256, gzPath);
    }

    public void logNetworkError(Instant when, URI url, String errorMessage) {
        try {
            appendCaptureLog(when, url, 0, "network_error", null, 0, null, errorMessage);
        } catch (IOException ignored) {
            // Avoid masking the original error if logging to JSONL also fails.
        }
    }

    static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private void atomicMove(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String buildMetaJson(URI url, FetchResult r, String sha256, long gzBytes) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"url\": \"").append(escapeJson(url.toString())).append("\",\n");
        sb.append("  \"requestedAt\": \"").append(r.requestedAt()).append("\",\n");
        sb.append("  \"receivedAt\": \"").append(r.receivedAt()).append("\",\n");
        sb.append("  \"status\": ").append(r.status()).append(",\n");
        sb.append("  \"sha256\": \"").append(sha256).append("\",\n");
        sb.append("  \"rawBytes\": ").append(r.body().length).append(",\n");
        sb.append("  \"gzipBytes\": ").append(gzBytes).append(",\n");
        sb.append("  \"headers\": {");
        boolean first = true;
        for (Map.Entry<String, String> entry : r.headers().entrySet()) {
            if (!first) sb.append(",");
            sb.append("\n    \"").append(escapeJson(entry.getKey())).append("\": \"")
                    .append(escapeJson(entry.getValue())).append("\"");
            first = false;
        }
        if (!first) sb.append("\n  ");
        sb.append("}\n}\n");
        return sb.toString();
    }

    private void appendCaptureLog(Instant ts, URI url, int status, String action,
                                  String sha256, int rawBytes, String file, String error) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ts\":\"").append(ts).append("\"");
        sb.append(",\"url\":\"").append(escapeJson(url.toString())).append("\"");
        sb.append(",\"status\":").append(status);
        sb.append(",\"action\":\"").append(action).append("\"");
        sb.append(",\"rawBytes\":").append(rawBytes);
        if (sha256 != null) sb.append(",\"sha256\":\"").append(sha256).append("\"");
        if (file != null) sb.append(",\"file\":\"").append(escapeJson(file)).append("\"");
        if (error != null) sb.append(",\"error\":\"").append(escapeJson(error)).append("\"");
        sb.append("}\n");

        Files.writeString(captureLogPath, sb.toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static String escapeJson(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}