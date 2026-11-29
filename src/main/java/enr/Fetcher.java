package enr;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes HTTP GET requests against the configured official data endpoint.
 */
public class Fetcher {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final List<String> TRACKED_HEADERS = List.of(
            "etag", "last-modified", "content-type", "cache-control", "retry-after", "date"
    );

    private final Config config;
    private final HttpClient client;

    public Fetcher(Config config) {
        this.config = config;
        this.client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public FetchResult fetch() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(config.url())
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", config.userAgent())
                .header("Accept", "application/json, */*")
                .GET()
                .build();

        Instant requestedAt = Instant.now();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        Instant receivedAt = Instant.now();

        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : TRACKED_HEADERS) {
            response.headers().firstValue(name).ifPresent(value -> headers.put(name, value));
        }

        return new FetchResult(
                requestedAt,
                receivedAt,
                response.statusCode(),
                Collections.unmodifiableMap(headers),
                response.body()
        );
    }
}