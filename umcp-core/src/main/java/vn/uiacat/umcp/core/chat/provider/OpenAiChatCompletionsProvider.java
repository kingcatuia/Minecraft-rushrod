package vn.uiacat.umcp.core.chat.provider;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import vn.uiacat.umcp.core.chat.ProviderSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;

/**
 * The "Chat Completions" wire format ({@code POST {base-url}/chat/completions}) that OpenAI-compatible servers
 * (local model servers, gateways) speak: {@code tools:[{type:"function", function:{...}}]},
 * {@code tool_calls} in the assistant message and {@code role:"tool"} messages with {@code tool_call_id} in reply.
 *
 * <p>Whether a given server really supports tool calling is that server's property; this adapter only speaks the
 * documented format. The API key is optional (local servers often have none).
 */
public final class OpenAiChatCompletionsProvider implements AiProvider {
    private final ProviderSettings settings;
    private final HttpJsonClient http;

    public OpenAiChatCompletionsProvider(ProviderSettings settings, HttpJsonClient http) {
        this.settings = settings;
        this.http = http;
    }

    @Override
    public String type() {
        return "openai-compatible";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        if (settings.hasKey()) {
            h.put("Authorization", "Bearer " + settings.apiKey());
        }
        return h;
    }

    @Override
    public AiSession open(Context context) {
        return new Session(context);
    }

    @Override
    public ProbeResult probe(Duration timeout) {
        return probeModels(http, settings, headers(), timeout, true);
    }

    /** {@code GET {base}/models}, shared with the OpenAI adapter. */
    static ProbeResult probeModels(HttpJsonClient http, ProviderSettings settings, Map<String, String> headers,
                                   Duration timeout, boolean lenient) {
        try {
            HttpJsonClient.Response r = http.get(URI.create(settings.baseUrl() + "/models"), headers, timeout);
            if (lenient && (r.status() == 404 || r.status() == 405 || r.status() == 501)) {
                return new ProbeResult(true, null, "The server answered but has no model list (HTTP " + r.status()
                        + "); the model id could not be checked.");
            }
            HttpJsonClient.requireSuccess(r);
            Map<String, Object> m = HttpJsonClient.parseObject(r);
            List<Object> data = Json.asArray(m.get("data"));
            if (data == null) {
                return new ProbeResult(true, null, "The server answered but sent no model list.");
            }
            boolean found = false;
            for (Object o : data) {
                Map<String, Object> model = Json.asObject(o);
                if (model != null && settings.model().equals(model.get("id"))) {
                    found = true;
                }
            }
            return new ProbeResult(true, found, "The provider answered the model list (" + settings.baseUrl() + ").");
        } catch (AiProviderException e) {
            return new ProbeResult(false, null, e.getMessage());
        }
    }

    /** Builds a call from a provider-sent id, name and raw (string or object) arguments. */
    static AiToolCall toCall(String id, String name, Object rawArguments) {
        if (rawArguments instanceof Map) {
            return new AiToolCall(id, name, Json.asObject(rawArguments));
        }
        try {
            return new AiToolCall(id, name, OpenAiResponsesProvider.parseArguments(
                    rawArguments instanceof String ? (String) rawArguments : null));
        } catch (JsonException e) {
            return new AiToolCall(id, name, new LinkedHashMap<>(), "The tool arguments were not a valid JSON object.");
        }
    }

    private final class Session implements AiSession {
        private final Context ctx;
        private final List<Object> messages = new ArrayList<>();
        private final List<Object> tools = new ArrayList<>();

        Session(Context ctx) {
            this.ctx = ctx;
            for (AiToolSpec t : ctx.tools()) {
                tools.add(Json.obj("type", "function", "function", Json.obj("name", t.name(), "description",
                        t.description(), "parameters", SchemaSanitizer.generic(t.schema()))));
            }
        }

        @Override
        public AiStep start(String userMessage) throws AiProviderException {
            if (!ctx.systemPrompt().isBlank()) {
                messages.add(Json.obj("role", "system", "content", ctx.systemPrompt()));
            }
            for (Turn t : ctx.history()) {
                messages.add(Json.obj("role", t.fromUser() ? "user" : "assistant", "content", t.text()));
            }
            messages.add(Json.obj("role", "user", "content", userMessage));
            return call();
        }

        @Override
        public AiStep submit(List<AiToolOutput> outputs) throws AiProviderException {
            for (AiToolOutput o : outputs) {
                messages.add(Json.obj("role", "tool", "tool_call_id", o.callId(), "content", o.text()));
            }
            return call();
        }

        private AiStep call() throws AiProviderException {
            Map<String, Object> body = Json.obj("model", settings.model(), "messages", messages);
            if (!tools.isEmpty()) {
                body.put("tools", tools);
            }
            body.put("max_tokens", ctx.maxOutputTokens());
            HttpJsonClient.Response r = http.post(URI.create(settings.baseUrl() + "/chat/completions"), headers(),
                    Json.write(body), ctx.requestTimeout());
            HttpJsonClient.requireSuccess(r);
            Map<String, Object> m = HttpJsonClient.parseObject(r);
            List<Object> choices = Json.asArray(m.get("choices"));
            Map<String, Object> choice = choices == null || choices.isEmpty() ? null : Json.asObject(choices.get(0));
            Map<String, Object> message = choice == null ? null : Json.asObject(choice.get("message"));
            if (message == null) {
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer has no choices[0].message.");
            }
            String text = message.get("content") instanceof String ? (String) message.get("content") : "";
            List<AiToolCall> calls = new ArrayList<>();
            List<Object> rawCalls = Json.asArray(message.get("tool_calls"));
            for (Object o : rawCalls == null ? List.of() : rawCalls) {
                Map<String, Object> call = Json.asObject(o);
                Map<String, Object> fn = call == null ? null : Json.asObject(call.get("function"));
                if (fn == null) {
                    continue;
                }
                calls.add(toCall(Json.asString(call.get("id")), Json.asString(fn.get("name")), fn.get("arguments")));
            }
            // echo a clean assistant message (no provider-specific extras that other servers may reject)
            Map<String, Object> echo = Json.obj("role", "assistant", "content", text);
            if (rawCalls != null && !calls.isEmpty()) {
                echo.put("tool_calls", rawCalls);
            }
            messages.add(echo);

            String reason = Json.asString(choice.get("finish_reason"));
            AiStep.Finish finish;
            if (!calls.isEmpty()) {
                finish = AiStep.Finish.TOOL_CALLS;
            } else if ("length".equals(reason)) {
                finish = AiStep.Finish.LENGTH;
            } else if ("content_filter".equals(reason)) {
                finish = AiStep.Finish.BLOCKED;
            } else {
                finish = AiStep.Finish.END;
            }
            return new AiStep(text, calls, finish);
        }
    }
}
