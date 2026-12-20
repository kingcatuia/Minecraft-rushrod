package vn.uiacat.umcp.core.chat;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import vn.uiacat.umcp.core.chat.provider.HttpJsonClient;

/**
 * Connection settings of one AI provider. This is the <b>AI provider's</b> API endpoint and credential - it has
 * nothing to do with the Minecraft MCP endpoint and access token. The API key lives only in memory and in the
 * environment/config file; {@link #toString()} never prints it.
 */
public final class ProviderSettings {
    public static final List<String> TYPES = List.of("anthropic", "openai", "gemini", "openai-compatible");

    private final String id;
    private final String type;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final String keySource;

    public ProviderSettings(String id, String type, String baseUrl, String model, String apiKey, String keySource) {
        this.id = id;
        this.type = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        this.baseUrl = baseUrl == null ? "" : stripTrailingSlash(baseUrl.trim());
        this.model = model == null ? "" : model.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.keySource = keySource == null ? "none" : keySource;
    }

    private static String stripTrailingSlash(String s) {
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    public String id() {
        return id;
    }

    public String type() {
        return type;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String model() {
        return model;
    }

    public boolean hasKey() {
        return !apiKey.isEmpty();
    }

    /** Where the key came from ({@code env:NAME}, {@code config} or {@code none}); never the key itself. */
    public String keySource() {
        return keySource;
    }

    /** The secret. Only provider adapters should call this, only to build the request header. */
    public String apiKey() {
        return apiKey;
    }

    /** A problem that stops this provider from being used, or {@code null}. */
    public String problem(boolean keyRequired) {
        if (!TYPES.contains(type)) {
            return "unknown provider type '" + type + "' (use one of " + TYPES + ")";
        }
        if (baseUrl.isEmpty()) {
            return "base-url is not set";
        }
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            return "base-url is not a valid URL";
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null) {
            return "base-url has no host";
        }
        if (!scheme.equals("https") && !(scheme.equals("http") && HttpJsonClient.isLoopbackHost(host))) {
            return "base-url must use https (plain http is only allowed for localhost)";
        }
        if (uri.getUserInfo() != null) {
            return "base-url must not contain credentials";
        }
        if (model.isEmpty()) {
            return "model is not set";
        }
        if (keyRequired && apiKey.isEmpty()) {
            return "no API key (set the environment variable named by api-key-env, or api-key)";
        }
        return null;
    }

    @Override
    public String toString() {
        return "ProviderSettings[id=" + id + ", type=" + type + ", model=" + model + ", key="
                + (hasKey() ? "set via " + keySource : "not set") + "]";
    }
}
