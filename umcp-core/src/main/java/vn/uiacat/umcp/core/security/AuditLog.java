package vn.uiacat.umcp.core.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.json.Json;

/** Append-only JSON-lines audit trail with size-based rotation. Every value is scrubbed of secrets and capped. */
public final class AuditLog {
    private static final int MAX_VALUE_CHARS = 400;

    private final Path file;
    private volatile long maxBytes;
    private volatile int keep;
    private final Clock clock;
    private final UmcpLogger log;
    private volatile boolean enabled;
    private boolean warned;

    public AuditLog(Path file, long maxBytes, int keep, Clock clock, UmcpLogger log) {
        this(file, maxBytes, keep, clock, log, true);
    }

    private AuditLog(Path file, long maxBytes, int keep, Clock clock, UmcpLogger log, boolean enabled) {
        this.file = file;
        this.maxBytes = Math.max(64 * 1024, maxBytes);
        this.keep = Math.max(1, keep);
        this.clock = clock;
        this.log = log;
        this.enabled = enabled;
    }

    /** Applies new settings (config reload) without losing the file or its history. */
    public void configure(boolean enabled, long maxBytes, int keep) {
        this.enabled = enabled;
        this.maxBytes = Math.max(64 * 1024, maxBytes);
        this.keep = Math.max(1, keep);
    }

    public boolean enabled() {
        return enabled;
    }

    public static AuditLog none() {
        return new AuditLog(null, 0, 1, Clock.systemUTC(), UmcpLogger.silent(), false);
    }

    public Path file() {
        return file;
    }

    public synchronized void record(String event, Map<String, Object> fields) {
        if (!enabled) {
            return;
        }
        try {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", clock.instant().toString());
            line.put("event", event);
            if (fields != null) {
                for (Map.Entry<String, Object> e : fields.entrySet()) {
                    line.put(e.getKey(), clean(e.getValue()));
                }
            }
            byte[] data = (Json.write(line) + "\n").getBytes(StandardCharsets.UTF_8);
            Files.createDirectories(file.toAbsolutePath().getParent());
            rotateIfNeeded(data.length);
            Files.write(file, data, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            if (!warned) {
                warned = true;
                log.warn("The audit log could not be written: " + e.getMessage());
            }
        }
    }

    private static Object clean(Object v) {
        if (v == null || v instanceof Boolean || v instanceof Number) {
            return v;
        }
        String s = Redactor.redact(String.valueOf(v));
        return s.length() > MAX_VALUE_CHARS ? Text.cut(s, MAX_VALUE_CHARS) + "…" : s;
    }

    private void rotateIfNeeded(int incoming) throws IOException {
        if (!Files.exists(file) || Files.size(file) + incoming <= maxBytes) {
            return;
        }
        Path last = file.resolveSibling(file.getFileName() + "." + keep);
        Files.deleteIfExists(last);
        for (int i = keep - 1; i >= 1; i--) {
            Path from = file.resolveSibling(file.getFileName() + "." + i);
            if (Files.exists(from)) {
                Files.move(from, file.resolveSibling(file.getFileName() + "." + (i + 1)),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.move(file, file.resolveSibling(file.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
    }
}
