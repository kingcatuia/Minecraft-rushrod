package vn.uiacat.umcp.core.chat.provider;

import vn.uiacat.umcp.core.chat.ProviderSettings;

/** Creates the adapter for a configured provider. New providers are added here and nowhere else. */
public final class AiProviders {
    private AiProviders() {
    }

    public static AiProvider create(ProviderSettings settings, HttpJsonClient http) {
        switch (settings.type()) {
            case "anthropic":
                return new AnthropicProvider(settings, http);
            case "openai":
                return new OpenAiResponsesProvider(settings, http);
            case "gemini":
                return new GeminiProvider(settings, http);
            case "openai-compatible":
                return new OpenAiChatCompletionsProvider(settings, http);
            default:
                throw new IllegalArgumentException("unknown provider type: " + settings.type());
        }
    }
}
