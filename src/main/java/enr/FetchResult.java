package enr;

import java.time.Instant;
import java.util.Map;

/**
 * Immutable representation of a single HTTP fetch response.
 */
public record FetchResult(
        Instant requestedAt,
        Instant receivedAt,
        int status,
        Map<String, String> headers,
        byte[] body
) {}