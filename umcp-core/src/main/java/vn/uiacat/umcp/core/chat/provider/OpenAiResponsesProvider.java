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
 * OpenAI Responses API ({@code POST /responses}), as documented at developers.openai.com: function tools
 * ({@code type:"function", name, description, parameters}), {@code function_call} items in the output, and
 * {@code function_call_output} items in the next input. The previous output items are echoed into the next input
 * unchanged (the documented stateless pattern), so reasoning items survive between tool rounds.
 */
public final class OpenAiResponsesProvider implements AiProvider {
    private final ProviderSettings settings;
    private final HttpJsonClient http;

    public OpenAiResponsesProvider(ProviderSettings settings, HttpJsonClient http) {
        this.settings = settings;
        this.http = http;
    }

    @Override
    public String type() {
        return "openai";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + settings.apiKey());
        return h;
    }

    @Override
    public AiSession open(Context context) {
        return new Session(context);
    }

    @Override
    public ProbeResult probe(Duration timeout) {
        return OpenAiChatCompletionsProvider.probeModels(http, settings, headers(), timeout, false);
    }

    private final class Session implements AiSession {
        private final Context ctx;
        private final List<Object> input = new ArrayList<>();
        private final List<Object> tools = new ArrayList<>();

        Session(Context ctx) {
            this.ctx = ctx;
            for (AiToolSpec t : ctx.tools()) {
                tools.add(Json.obj("type", "function", "name", t.name(), "description", t.description(),
                        "parameters", SchemaSanitizer.generic(t.schema()), "strict", Boolean.FALSE));
            }
        }

        @Override
        public AiStep start(String userMessage) throws AiProviderException {
            for (Turn t : ctx.history()) {
                input.add(Json.obj("role", t.fromUser() ? "user" : "assistant", "content", t.text()));
            }
            input.add(Json.obj("role", "user", "content", userMessage));
            return call();
        }

        @Override
        public AiStep submit(List<AiToolOutput> outputs) throws AiProviderException {
            for (AiToolOutput o : outputs) {
                input.add(Json.obj("type", "function_call_output", "call_id", o.callId(), "output", o.text()));
            }
            return call();
        }

        private AiStep call() throws AiProviderException {
            Map<String, Object> body = Json.obj("model", settings.model());
            if (!ctx.systemPrompt().isBlank()) {
                body.put("instructions", ctx.systemPrompt());
            }
            body.put("input", input);
            if (!tools.isEmpty()) {
                body.put("tools", tools);
            }
            body.put("max_output_tokens", ctx.maxOutputTokens());
            HttpJsonClient.Response r = http.post(URI.create(settings.baseUrl() + "/responses"), headers(),
                    Json.write(body), ctx.requestTimeout());
            HttpJsonClient.requireSuccess(r);
            Map<String, Object> m = HttpJsonClient.parseObject(r);

            String status = Json.asString(m.get("status"));
            if ("failed".equals(status)) {
                Map<String, Object> err = Json.asObject(m.get("error"));
                String why = err == null ? "" : String.valueOf(err.get("message"));
                throw new AiProviderException(AiProviderException.Kind.SERVER, "The AI provider failed the response"
                        + (why.isEmpty() ? "." : ": " + why));
            }
            List<Object> output = Json.asArray(m.get("output"));
            if (output == null) {
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer has no output list.");
            }
            StringBuilder text = new StringBuilder();
            StringBuilder refusal = new StringBuilder();
            List<AiToolCall> calls = new ArrayList<>();
            for (Object o : output) {
                Map<String, Object> item = Json.asObject(o);
                if (item == null) {
                    continue;
                }
                String type = Json.asString(item.get("type"));
                if ("message".equals(type)) {
                    List<Object> parts = Json.asArray(item.get("content"));
                    for (Object po : parts == null ? List.of() : parts) {
                        Map<String, Object> part = Json.asObject(po);
                        if (part == null) {
                            continue;
                        }
                        String pt = Json.asString(part.get("type"));
                        if ("output_text".equals(pt) && part.get("text") instanceof String) {
                            text.append((String) part.get("text"));
                        } else if ("refusal".equals(pt) && part.get("refusal") instanceof String) {
                            refusal.append((String) part.get("refusal"));
                        }
                    }
                } else if ("function_call".equals(type)) {
                    calls.add(parseCall(item));
                }
            }
            input.addAll(output); // echoed unchanged: the documented way to continue after tool calls

            AiStep.Finish finish;
            if (!calls.isEmpty()) {
                finish = AiStep.Finish.TOOL_CALLS;
            } else if ("incomplete".equals(status)) {
                Map<String, Object> details = Json.asObject(m.get("incomplete_details"));
                String reason = details == null ? null : Json.asString(details.get("reason"));
                finish = "content_filter".equals(reason) ? AiStep.Finish.BLOCKED : AiStep.Finish.LENGTH;
            } else if (text.length() == 0 && refusal.length() > 0) {
                finish = AiStep.Finish.BLOCKED;
            } else {
                finish = AiStep.Finish.END;
            }
            return new AiStep(text.length() > 0 ? text.toString() : refusal.toString(), calls, finish);
        }

        private AiToolCall parseCall(Map<String, Object> item) {
            String id = Json.asString(item.get("call_id"));
            String name = Json.asString(item.get("name"));
            Object raw = item.get("arguments");
            return OpenAiChatCompletionsProvider.toCall(id, name, raw);
        }
    }

    static Map<String, Object> parseArguments(String json) throws JsonException {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> m = Json.asObject(Json.parse(json));
        if (m == null) {
            throw new JsonException("arguments are not a JSON object");
        }
        return m;
    }
}
