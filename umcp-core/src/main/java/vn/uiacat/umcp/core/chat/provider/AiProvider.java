package vn.uiacat.umcp.core.chat.provider;

import java.time.Duration;
import java.util.List;

/**
 * An adapter to one AI provider's own API. It knows nothing about Minecraft or MCP: it turns "system prompt +
 * history + tools + user message" into that provider's documented request format and back.
 *
 * <p>This is the <b>AI provider</b> side (provider API endpoint + provider API key). It is unrelated to the
 * Minecraft MCP endpoint and access token, which never reach an adapter.
 */
public interface AiProvider {
    /** One finished exchange kept as history. Text only: tool calls and results of earlier requests are not replayed. */
    record Turn(boolean fromUser, String text) {
    }

    /** Everything an adapter needs to open one request. */
    record Context(String systemPrompt, List<AiToolSpec> tools, List<Turn> history, int maxOutputTokens,
                   Duration requestTimeout) {
    }

    /**
     * Result of {@link #probe}: a real round trip to the provider's model-listing endpoint.
     *
     * @param ok          the provider answered and accepted our credentials
     * @param modelListed whether the configured model id appears in the provider's list; {@code null} when the
     *                    provider offers no usable list
     * @param message     short, safe description
     */
    record ProbeResult(boolean ok, Boolean modelListed, String message) {
    }

    /** The provider type id ({@code anthropic}, {@code openai}, {@code gemini}, {@code openai-compatible}). */
    String type();

    AiSession open(Context context);

    /** Checks the connection and the API key with the provider's documented model-listing call. Blocking. */
    ProbeResult probe(Duration timeout);
}
