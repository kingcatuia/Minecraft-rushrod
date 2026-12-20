package vn.uiacat.umcp.core.transport;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import vn.uiacat.umcp.core.mcp.SseSink;

/** The server-to-client half of one legacy HTTP+SSE connection, written straight to the HTTP exchange. */
final class SseStream implements SseSink {
    private static final long STUCK_AFTER_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final HttpExchange exchange;
    private final OutputStream out;
    private final Object lock = new Object();
    private volatile boolean open = true;
    private volatile long sendingSince;

    private SseStream(HttpExchange exchange, OutputStream out) {
        this.exchange = exchange;
        this.out = out;
    }

    /** Sends the response headers and keeps the exchange open for streaming. */
    static SseStream start(HttpExchange exchange) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("Content-Type", "text/event-stream; charset=utf-8");
        h.set("Cache-Control", "no-cache, no-transform");
        h.set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0); // length 0 = chunked, stays open until closed
        return new SseStream(exchange, exchange.getResponseBody());
    }

    @Override
    public boolean send(String event, String data) {
        StringBuilder sb = new StringBuilder(data.length() + 32);
        if (event != null) {
            sb.append("event: ").append(event).append('\n');
        }
        for (String line : data.split("\r?\n", -1)) {
            sb.append("data: ").append(line).append('\n');
        }
        sb.append('\n');
        return write(sb.toString());
    }

    /** A comment line: keeps proxies from timing the stream out and reveals a dead client. */
    boolean ping() {
        return write(": ping\n\n");
    }

    /** True if a write has been blocked for too long (client not reading). */
    boolean stuck() {
        long since = sendingSince;
        return since != 0 && System.nanoTime() - since > STUCK_AFTER_NANOS;
    }

    private boolean write(String text) {
        if (!open) {
            return false;
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        synchronized (lock) {
            if (!open) {
                return false;
            }
            sendingSince = System.nanoTime();
            try {
                out.write(bytes);
                out.flush();
                return true;
            } catch (IOException | RuntimeException e) {
                close();
                return false;
            } finally {
                sendingSince = 0;
            }
        }
    }

    @Override
    public void close() {
        if (!open) {
            return;
        }
        open = false;
        try {
            exchange.close();
        } catch (RuntimeException ignored) {
            // already closed by the other side
        }
    }

    @Override
    public boolean isOpen() {
        return open;
    }
}
