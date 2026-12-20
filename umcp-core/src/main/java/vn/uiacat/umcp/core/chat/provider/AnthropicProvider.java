package vn.uiacat.umcp.core.chat.provider;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import vn.uiacat.umcp.core.chat.ProviderSettings;
import vn.uiacat.umcp.core.json.Json;

/**
 * Anthropic Messages API ({@code POST /v1/messages}), as documented at platform.claude.com: {@code x-api-key} and
 * {@code anthropic-version} headers, tools with {@code input_schema}, {@code tool_use} blocks in the answer, and
 * one user message with {@code tool_result} blocks (first) in reply. The assistant's content is echoed back
 * unchanged, which is what the API requires between tool rounds.
 */
public final class AnthropicProvider implements AiProvider {
    static final String API_VERSION = "2023-06-01";

    private final ProviderSettings settings;
    private final HttpJsonClient http;

    public AnthropicProvider(ProviderSettings settings, HttpJsonClient http) {
        this.settings = settings;
        this.http = http;
    }

    @Override
    public String type() {
        return "anthropic";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-api-key", settings.apiKey());
        h.put("anthropic-version", API_VERSION);
        return h;
    }

    @Override
    public AiSession open(Context context) {
        return new Session(context);
    }

    @Override
    public ProbeResult probe(Duration timeout) {
        try {
            String after = null;
            boolean found = false;
            boolean more;
            int pages = 0;
            do {
                String q = "?limit=1000" + (after == null ? "" : "&after_id=" + URLEncoder.encode(after,
                        StandardCharsets.UTF_8));
                HttpJsonClient.Response r = http.get(URI.create(settings.baseUrl() + "/v1/models" + q), headers(),
                        timeout);
                HttpJsonClient.requireSuccess(r);
                Map<String, Object> m = HttpJsonClient.parseObject(r);
                for (Object o : Json.asArray(m.get("data")) == null ? List.of() : Json.asArray(m.get("data"))) {
                    Map<String, Object> model = Json.asObject(o);
                    if (model != null && settings.model().equals(model.get("id"))) {
                        found = true;
                    }
                }
                more = Boolean.TRUE.equals(m.get("has_more"));
                after = Json.asString(m.get("last_id"));
            } while (!found && more && after != null && ++pages < 5);
            Boolean listed = found ? Boolean.TRUE : (more ? null : Boolean.FALSE);
            return new ProbeResult(true, listed, "Anthropic answered the model list (" + settings.baseUrl() + ").");
        } catch (AiProviderException e) {
            return new ProbeResult(false, null, e.getMessage());
        }
    }

    private final class Session implements AiSession {
        private final Context ctx;
        private final List<Object> messages = new ArrayList<>();
        private final List<Object> tools = new ArrayList<>();

        Session(Context ctx) {
            this.ctx = ctx;
            for (AiToolSpec t : ctx.tools()) {
                tools.add(Json.obj("name", t.name(), "description", t.description(), "input_schema",
                        SchemaSanitizer.generic(t.schema())));
            }
        }

        @Override
        public AiStep start(String userMessage) throws AiProviderException {
            for (Turn t : ctx.history()) {
                messages.add(Json.obj("role", t.fromUser() ? "user" : "assistant", "content", t.text()));
            }
            messages.add(Json.obj("role", "user", "content", userMessage));
            return call();
        }

        @Override
        public AiStep submit(List<AiToolOutput> outputs) throws AiProviderException {
            List<Object> blocks = new ArrayList<>();
            for (AiToolOutput o : outputs) {
                Map<String, Object> b = Json.obj("type", "tool_result", "tool_use_id", o.callId(), "content",
                        o.text());
                if (o.error()) {
                    b.put("is_error", Boolean.TRUE);
                }
                blocks.add(b);
            }
            messages.add(Json.obj("role", "user", "content", blocks));
            return call();
        }

        private AiStep call() throws AiProviderException {
            Map<String, Object> body = Json.obj("model", settings.model(), "max_tokens", ctx.maxOutputTokens());
            if (!ctx.systemPrompt().isBlank()) {
                body.put("system", ctx.systemPrompt());
            }
            body.put("messages", messages);
            if (!tools.isEmpty()) {
                body.put("tools", tools);
            }
            HttpJsonClient.Response r = http.post(URI.create(settings.baseUrl() + "/v1/messages"), headers(),
                    Json.write(body), ctx.requestTimeout());
            HttpJsonClient.requireSuccess(r);
            Map<String, Object> m = HttpJsonClient.parseObject(r);
            if ("error".equals(m.get("type"))) {
                throw new AiProviderException(AiProviderException.Kind.SERVER,
                        "The AI provider returned an error object.");
            }
            List<Object> content = Json.asArray(m.get("content"));
            if (content == null) {
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer has no content list.");
            }
            StringBuilder text = new StringBuilder();
            List<AiToolCall> calls = new ArrayList<>();
            for (Object o : content) {
                Map<String, Object> block = Json.asObject(o);
                if (block == null) {
                    continue;
                }
                String type = Json.asString(block.get("type"));
                if ("text".equals(type)) {
                    String t = Json.asString(block.get("text"));
                    if (t != null) {
                        text.append(t);
                    }
                } else if ("tool_use".equals(type)) {
                    Map<String, Object> input = Json.asObject(block.get("input"));
                    calls.add(new AiToolCall(Json.asString(block.get("id")), Json.asString(block.get("name")),
                            input == null ? new LinkedHashMap<>() : input));
                }
            }
            // echoed back unchanged (including thinking blocks), as the API requires between tool rounds
            messages.add(Json.obj("role", "assistant", "content", content));
            String stop = Json.asString(m.get("stop_reason"));
            AiStep.Finish finish;
            if (!calls.isEmpty() || "tool_use".equals(stop)) {
                if (calls.isEmpty()) {
                    throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                            "The AI provider said tool_use but sent no tool call.");
                }
                finish = AiStep.Finish.TOOL_CALLS;
            } else if ("max_tokens".equals(stop) || "model_context_window_exceeded".equals(stop)) {
                finish = AiStep.Finish.LENGTH;
            } else if ("refusal".equals(stop)) {
                finish = AiStep.Finish.BLOCKED;
            } else if ("end_turn".equals(stop) || "stop_sequence".equals(stop)) {
                finish = AiStep.Finish.END;
            } else {
                finish = AiStep.Finish.OTHER;
            }
            return new AiStep(text.toString(), calls, finish);
        }
    }
}
