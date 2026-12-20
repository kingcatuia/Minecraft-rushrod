package vn.uiacat.umcp.core.chat.provider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;
import vn.uiacat.umcp.core.security.Redactor;

/**
 * The only place that sends data to an AI provider. Rules enforced here, whatever the adapter does:
 * <ul>
 *   <li>https only (plain http only for loopback, for local model servers);</li>
 *   <li>redirects are never followed, so an API key header can never be forwarded to another host;</li>
 *   <li>the response size is capped;</li>
 *   <li>errors never contain request headers or the key, and provider error text is scrubbed.</li>
 * </ul>
 * It uses the JVM's default proxy settings. It must be called from worker threads, never the game thread.
 */
public final class HttpJsonClient {
    private final HttpClient client;
    private final int maxBytes;

    public HttpJsonClient(Duration connectTimeout, int maxResponseBytes) {
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(connectTimeout).build();
        this.maxBytes = maxResponseBytes;
    }

    public HttpJsonClient() {
        this(Duration.ofSeconds(10), 2 * 1024 * 1024);
    }

    /** An HTTP answer. {@code headers} are lower-cased names with their first value. */
    public record Response(int status, String body, Map<String, String> headers) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    public Response post(URI uri, Map<String, String> headers, String jsonBody, Duration timeout)
            throws AiProviderException {
        HttpRequest.Builder b = builder(uri, headers, timeout).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        return send(b.build(), uri);
    }

    /** Is this host name the machine itself? Only then may a provider URL use plain http (a local model server). */
    public static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
    }

    public Response get(URI uri, Map<String, String> headers, Duration timeout) throws AiProviderException {
        return send(builder(uri, headers, timeout).GET().build(), uri);
    }

    private HttpRequest.Builder builder(URI uri, Map<String, String> headers, Duration timeout)
            throws AiProviderException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost();
        if (!(scheme.equals("https") || (scheme.equals("http") && isLoopbackHost(host)))) {
            throw new AiProviderException(AiProviderException.Kind.CONFIG,
                    "Refusing to send data over plain http to " + host + " (https is required).");
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json");
        for (Map.Entry<String, String> h : headers.entrySet()) {
            b.header(h.getKey(), h.getValue());
        }
        return b;
    }

    private Response send(HttpRequest request, URI uri) throws AiProviderException {
        String host = uri.getHost();
        try {
            HttpResponse<InputStream> r = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = r.body()) {
                byte[] body = readCapped(in);
                Map<String, String> headers = new HashMap<>();
                r.headers().map().forEach((k, v) -> {
                    if (!v.isEmpty()) {
                        headers.put(k.toLowerCase(Locale.ROOT), v.get(0));
                    }
                });
                return new Response(r.statusCode(), new String(body, StandardCharsets.UTF_8), headers);
            }
        } catch (HttpTimeoutException e) {
            throw new AiProviderException(AiProviderException.Kind.TIMEOUT,
                    "The AI provider (" + host + ") did not answer in time.", 0, 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiProviderException(AiProviderException.Kind.CANCELLED, "The request was cancelled.", 0, 0, e);
        } catch (IOException e) {
            if (e instanceof TooLarge) {
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer was larger than " + (maxBytes / 1024) + " KiB and was dropped.", 0, 0,
                        e);
            }
            throw new AiProviderException(AiProviderException.Kind.NETWORK,
                    "Cannot reach the AI provider (" + host + "): " + e.getClass().getSimpleName() + ".", 0, 0, e);
        }
    }

    private static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private byte[] readCapped(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
            if (out.size() > maxBytes) {
                throw new TooLarge();
            }
        }
        return out.toByteArray();
    }

    /**
     * Maps a non-2xx answer to the failure it means. Returns normally for 2xx. The provider's own error text is
     * included (it explains problems such as an unknown model) after being cut and scrubbed.
     */
    public static void requireSuccess(Response r) throws AiProviderException {
        if (r.ok()) {
            return;
        }
        String detail = errorText(r.body());
        String suffix = detail.isEmpty() ? "" : ": " + detail;
        long retry = 0;
        String ra = r.headers().get("retry-after");
        if (ra != null) {
            try {
                retry = Math.max(0, Math.min(3600, Long.parseLong(ra.trim())));
            } catch (NumberFormatException ignored) {
                // an HTTP date; not worth parsing
            }
        }
        int s = r.status();
        AiProviderException.Kind kind;
        String what;
        if (s == 401 || s == 403) {
            kind = AiProviderException.Kind.AUTH;
            what = "The AI provider rejected the API key (HTTP " + s + ")";
        } else if (s == 429) {
            kind = AiProviderException.Kind.RATE_LIMIT;
            what = "The AI provider's rate limit or quota was reached (HTTP 429)";
        } else if (s >= 300 && s < 400) {
            kind = AiProviderException.Kind.PROTOCOL;
            what = "The AI provider answered with a redirect (HTTP " + s + "); redirects are never followed. "
                    + "Check base-url";
            suffix = "";
        } else if (s >= 500) {
            kind = AiProviderException.Kind.SERVER;
            what = "The AI provider had an error (HTTP " + s + ")";
        } else {
            kind = AiProviderException.Kind.BAD_REQUEST;
            what = "The AI provider refused the request (HTTP " + s + ")";
        }
        throw new AiProviderException(kind, what + suffix, s, retry, null);
    }

    /** Pulls a short message out of the usual provider error shapes; falls back to the start of the body. */
    static String errorText(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String found = null;
        try {
            Map<String, Object> m = Json.asObject(Json.parse(body));
            if (m != null) {
                Object err = m.get("error");
                if (err instanceof Map) {
                    found = Json.asString(Json.asObject(err).get("message"));
                } else if (err instanceof String) {
                    found = (String) err;
                }
                if (found == null) {
                    found = Json.asString(m.get("message"));
                }
            }
        } catch (JsonException | RuntimeException ignored) {
            // not JSON; use the text itself
        }
        String text = found != null ? found : body;
        return Redactor.redact(Text.sanitize(text.replace('\n', ' '), 240));
    }

    /** Parses a 2xx body as a JSON object or fails with a protocol error. */
    public static Map<String, Object> parseObject(Response r) throws AiProviderException {
        try {
            Map<String, Object> m = Json.asObject(Json.parse(r.body()));
            if (m == null) {
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer was not a JSON object.");
            }
            return m;
        } catch (JsonException e) {
            throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                    "The AI provider's answer was not valid JSON.", r.status(), 0, e);
        }
    }
}
