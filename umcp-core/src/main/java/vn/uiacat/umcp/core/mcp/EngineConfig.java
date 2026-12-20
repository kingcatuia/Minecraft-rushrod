package vn.uiacat.umcp.core.mcp;

/**
 * Tunable runtime limits of the engine.
 *
 * @param toolTimeoutMs      how long a tool may wait for the game's main thread
 * @param maxConcurrentTools simultaneous tool executions across all clients
 * @param toolCallsPerMinute sustained tool-call rate for all clients together (0 = unlimited)
 * @param maxResultChars     longest text a tool result may carry
 * @param listTtlMs          cache hint for {@code tools/list} / {@code server/discover} (modern era)
 */
public record EngineConfig(long toolTimeoutMs, int maxConcurrentTools, int toolCallsPerMinute, int maxResultChars,
                           long listTtlMs) {
    public static EngineConfig defaults() {
        return new EngineConfig(8_000, 6, 120, 64_000, 30_000);
    }
}
