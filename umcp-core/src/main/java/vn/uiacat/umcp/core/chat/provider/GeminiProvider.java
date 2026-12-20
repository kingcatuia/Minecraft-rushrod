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
 * Google Gemini API ({@code POST /v1beta/models/{model}:generateContent}), as documented at ai.google.dev:
 * {@code x-goog-api-key} header (never a key in the URL), {@code tools[].functionDeclarations}, {@code functionCall}
 * parts in the answer and {@code functionResponse} parts in the next user content. The model's content object is
 * echoed back unchanged, which carries the thought signatures newer models require.
 */
public final class GeminiProvider implements AiProvider {
    private final ProviderSettings settings;
    private final HttpJsonClient http;

    public GeminiProvider(ProviderSettings settings, HttpJsonClient http) {
        this.settings = settings;
        this.http = http;
    }

    @Override
    public String type() {
        return "gemini";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-goog-api-key", settings.apiKey());
        return h;
    }

    private String modelId() {
        String m = settings.model();
        return m.startsWith("models/") ? m.substring("models/".length()) : m;
    }

    @Override
    public AiSession open(Context context) {
        return new Session(context);
    }

    @Override
    public ProbeResult probe(Duration timeout) {
        try {
            String token = null;
            boolean found = false;
            boolean more;
            int pages = 0;
            do {
                String q = "?pageSize=1000" + (token == null ? "" : "&pageToken=" + URLEncoder.encode(token,
                        StandardCharsets.UTF_8));
                HttpJsonClient.Response r = http.get(URI.create(settings.baseUrl() + "/models" + q), headers(),
                        timeout);
                HttpJsonClient.requireSuccess(r);
                Map<String, Object> m = HttpJsonClient.parseObject(r);
                List<Object> models = Json.asArray(m.get("models"));
                for (Object o : models == null ? List.of() : models) {
                    Map<String, Object> model = Json.asObject(o);
                    if (model == null) {
                        continue;
                    }
                    String name = Json.asString(model.get("name"));
                    String base = Json.asString(model.get("baseModelId"));
                    if (("models/" + modelId()).equals(name) || modelId().equals(base)) {
                        found = true;
                    }
                }
                token = Json.asString(m.get("nextPageToken"));
                more = token != null && !token.isEmpty();
            } while (!found && more && ++pages < 5);
            Boolean listed = found ? Boolean.TRUE : (more ? null : Boolean.FALSE);
            return new ProbeResult(true, listed, "Gemini answered the model list (" + settings.baseUrl() + ").");
        } catch (AiProviderException e) {
            return new ProbeResult(false, null, e.getMessage());
        }
    }

    private final class Session implements AiSession {
        private final Context ctx;
        private final List<Object> contents = new ArrayList<>();
        private final List<Object> declarations = new ArrayList<>();

        Session(Context ctx) {
            this.ctx = ctx;
            for (AiToolSpec t : ctx.tools()) {
                Map<String, Object> decl = Json.obj("name", t.name(), "description", t.description());
                Map<String, Object> params = SchemaSanitizer.gemini(t.schema());
                if (params != null) {
                    decl.put("parameters", params);
                }
                declarations.add(decl);
            }
        }

        private Map<String, Object> text(String role, String text) {
            return Json.obj("role", role, "parts", Json.arr(Json.obj("text", text)));
        }

        @Override
        public AiStep start(String userMessage) throws AiProviderException {
            for (Turn t : ctx.history()) {
                contents.add(text(t.fromUser() ? "user" : "model", t.text()));
            }
            contents.add(text("user", userMessage));
            return call();
        }

        @Override
        public AiStep submit(List<AiToolOutput> outputs) throws AiProviderException {
            List<Object> parts = new ArrayList<>();
            for (AiToolOutput o : outputs) {
                Map<String, Object> fr = Json.obj("name", o.name());
                if (o.callId() != null) {
                    fr.put("id", o.callId());
                }
                fr.put("response", Json.obj(o.error() ? "error" : "result", o.text()));
                parts.add(Json.obj("functionResponse", fr));
            }
            contents.add(Json.obj("role", "user", "parts", parts));
            return call();
        }

        private AiStep call() throws AiProviderException {
            Map<String, Object> body = new LinkedHashMap<>();
            if (!ctx.systemPrompt().isBlank()) {
                body.put("systemInstruction", Json.obj("parts", Json.arr(Json.obj("text", ctx.systemPrompt()))));
            }
            body.put("contents", contents);
            if (!declarations.isEmpty()) {
                body.put("tools", Json.arr(Json.obj("functionDeclarations", declarations)));
            }
            body.put("generationConfig", Json.obj("maxOutputTokens", ctx.maxOutputTokens()));
            URI uri = URI.create(settings.baseUrl() + "/models/" + URLEncoder.encode(modelId(),
                    StandardCharsets.UTF_8) + ":generateContent");
            HttpJsonClient.Response r = http.post(uri, headers(), Json.write(body), ctx.requestTimeout());
            HttpJsonClient.requireSuccess(r);
            Map<String, Object> m = HttpJsonClient.parseObject(r);

            List<Object> candidates = Json.asArray(m.get("candidates"));
            if (candidates == null || candidates.isEmpty()) {
                Map<String, Object> feedback = Json.asObject(m.get("promptFeedback"));
                if (feedback != null && feedback.get("blockReason") != null) {
                    return new AiStep("", List.of(), AiStep.Finish.BLOCKED);
                }
                throw new AiProviderException(AiProviderException.Kind.PROTOCOL,
                        "The AI provider's answer has no candidates.");
            }
            Map<String, Object> candidate = Json.asObject(candidates.get(0));
            String reason = candidate == null ? null : Json.asString(candidate.get("finishReason"));
            Map<String, Object> content = candidate == null ? null : Json.asObject(candidate.get("content"));
            StringBuilder text = new StringBuilder();
            List<AiToolCall> calls = new ArrayList<>();
            if (content != null) {
                List<Object> parts = Json.asArray(content.get("parts"));
                for (Object po : parts == null ? List.of() : parts) {
                    Map<String, Object> part = Json.asObject(po);
                    if (part == null) {
                        continue;
                    }
                    Map<String, Object> fc = Json.asObject(part.get("functionCall"));
                    if (fc != null) {
                        Map<String, Object> args = Json.asObject(fc.get("args"));
                        calls.add(new AiToolCall(Json.asString(fc.get("id")), Json.asString(fc.get("name")),
                                args == null ? new LinkedHashMap<>() : args));
                    } else if (part.get("text") instanceof String && !Boolean.TRUE.equals(part.get("thought"))) {
                        text.append((String) part.get("text"));
                    }
                }
                Map<String, Object> echo = new LinkedHashMap<>(content);
                echo.putIfAbsent("role", "model");
                contents.add(echo); // the model's own content, unchanged (it carries thought signatures)
            }
            AiStep.Finish finish;
            if (!calls.isEmpty()) {
                finish = AiStep.Finish.TOOL_CALLS;
            } else if ("MAX_TOKENS".equals(reason)) {
                finish = AiStep.Finish.LENGTH;
            } else if (reason != null && !reason.equals("STOP") && !reason.equals("FINISH_REASON_UNSPECIFIED")
                    && !reason.equals("OTHER") && !reason.equals("MALFORMED_FUNCTION_CALL")) {
                finish = AiStep.Finish.BLOCKED; // SAFETY, RECITATION, BLOCKLIST, PROHIBITED_CONTENT, SPII, ...
            } else if ("MALFORMED_FUNCTION_CALL".equals(reason)) {
                finish = AiStep.Finish.OTHER;
            } else {
                finish = AiStep.Finish.END;
            }
            return new AiStep(text.toString(), calls, finish);
        }
    }
}
