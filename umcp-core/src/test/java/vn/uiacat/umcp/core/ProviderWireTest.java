package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import vn.uiacat.umcp.core.ChatTestSupport.MockApiServer;
import vn.uiacat.umcp.core.chat.ProviderSettings;
import vn.uiacat.umcp.core.chat.provider.AiProvider;
import vn.uiacat.umcp.core.chat.provider.AiProviderException;
import vn.uiacat.umcp.core.chat.provider.AiProviders;
import vn.uiacat.umcp.core.chat.provider.AiSession;
import vn.uiacat.umcp.core.chat.provider.AiStep;
import vn.uiacat.umcp.core.chat.provider.AiToolOutput;
import vn.uiacat.umcp.core.chat.provider.AiToolSpec;
import vn.uiacat.umcp.core.chat.provider.AnthropicProvider;
import vn.uiacat.umcp.core.chat.provider.GeminiProvider;
import vn.uiacat.umcp.core.chat.provider.HttpJsonClient;
import vn.uiacat.umcp.core.chat.provider.OpenAiChatCompletionsProvider;
import vn.uiacat.umcp.core.chat.provider.OpenAiResponsesProvider;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.Tools;

/**
 * Provider adapters against a LOCAL MOCK server that answers in the wire format each provider's documentation
 * describes (paths, headers, field names, tool-call round trip, error statuses). This checks that our side
 * builds the documented requests and reads the documented answers. It does NOT show that a real provider accepts
 * them: no real provider was called, because no API key was available or requested.
 */
public class ProviderWireTest {
    private static final String KEY = "test-key-0123456789abcdef";
    private static final HttpJsonClient HTTP = new HttpJsonClient(Duration.ofSeconds(2), 64 * 1024);

    private MockApiServer server;

    @Before
    public void start() {
        server = new MockApiServer();
    }

    @After
    public void stop() {
        server.close();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static AiToolSpec echoTool() {
        return new AiToolSpec("test_echo", "Echo the text back.",
                Tools.schema().string("text", "text to echo", true).build());
    }

    private static AiProvider.Context ctx(List<AiToolSpec> tools) {
        return new AiProvider.Context("SYSTEM PROMPT", tools,
                List.of(new AiProvider.Turn(true, "earlier q"), new AiProvider.Turn(false, "earlier a")), 256,
                Duration.ofSeconds(5));
    }

    private AiProvider anthropic(String key) {
        return new AnthropicProvider(new ProviderSettings("claude", "anthropic", server.base(), "claude-sonnet-5-5",
                key, "test"), HTTP);
    }

    private AiProvider openai() {
        return new OpenAiResponsesProvider(new ProviderSettings("gpt", "openai", server.base() + "/v1", "gpt-test",
                KEY, "test"), HTTP);
    }

    private AiProvider compat(String key) {
        return new OpenAiChatCompletionsProvider(new ProviderSettings("local", "openai-compatible",
                server.base() + "/v1", "local-model", key, "test"), HTTP);
    }

    private AiProvider gemini(String model) {
        return new GeminiProvider(new ProviderSettings("gem", "gemini", server.base() + "/v1beta", model, KEY, "test"),
                HTTP);
    }

    private static Object arr(Object... items) {
        return Json.arr(items);
    }

    private static Map<String, Object> obj(Object... kv) {
        return Json.obj(kv);
    }

    @SuppressWarnings("unchecked")
    private static <T> T at(Object json, Object... path) {
        Object cur = json;
        for (Object p : path) {
            cur = p instanceof Integer ? ((List<Object>) cur).get((Integer) p) : ((Map<String, Object>) cur).get(p);
        }
        return (T) cur;
    }

    private static void assertKind(AiProviderException.Kind kind, AiProvider provider) {
        try {
            provider.open(ctx(List.of())).start("x");
            fail("expected " + kind);
        } catch (AiProviderException e) {
            assertEquals(e.getMessage(), kind, e.kind());
        }
    }

    // ------------------------------------------------------------------------------------------ Anthropic

    @Test
    public void anthropicRequestFollowsTheDocumentedShape() throws Exception {
        server.replyJson(obj("id", "msg_1", "type", "message", "role", "assistant", "content",
                arr(obj("type", "text", "text", "hi!")), "stop_reason", "end_turn"));
        AiStep step = anthropic(KEY).open(ctx(List.of(echoTool()))).start("hello");
        assertEquals("hi!", step.text());
        assertEquals(AiStep.Finish.END, step.finish());

        MockApiServer.Seen req = server.seen.get(0);
        assertEquals("POST", req.method());
        assertEquals("/v1/messages", req.path());
        assertEquals(KEY, req.header("x-api-key"));
        assertEquals("2023-06-01", req.header("anthropic-version"));
        assertNull("the key is not sent as a bearer token", req.header("authorization"));
        assertEquals("application/json", req.header("content-type"));
        Map<String, Object> body = req.json();
        assertEquals("claude-sonnet-5-5", body.get("model"));
        assertEquals(256L, ((Number) body.get("max_tokens")).longValue());
        assertEquals("SYSTEM PROMPT", body.get("system"));
        assertEquals(arr(obj("role", "user", "content", "earlier q"), obj("role", "assistant", "content", "earlier a"),
                obj("role", "user", "content", "hello")), body.get("messages"));
        assertEquals("test_echo", at(body, "tools", 0, "name"));
        assertEquals("Echo the text back.", at(body, "tools", 0, "description"));
        assertEquals("object", at(body, "tools", 0, "input_schema", "type"));
        assertEquals("string", at(body, "tools", 0, "input_schema", "properties", "text", "type"));
        assertFalse("the key is never in the body", req.body().contains(KEY));
    }

    @Test
    public void anthropicToolRoundTripEchoesTheAssistantContentAndAnswersWithToolResultBlocks() throws Exception {
        Object firstContent = arr(obj("type", "thinking", "thinking", "hmm", "signature", "sig123"),
                obj("type", "text", "text", "Checking"),
                obj("type", "tool_use", "id", "toolu_01", "name", "test_echo", "input", obj("text", "hi")));
        server.replyJson(obj("type", "message", "role", "assistant", "content", firstContent, "stop_reason",
                "tool_use"));
        server.replyJson(obj("type", "message", "role", "assistant", "content", arr(obj("type", "text", "text", "done")),
                "stop_reason", "end_turn"));

        AiSession session = anthropic(KEY).open(ctx(List.of(echoTool())));
        AiStep first = session.start("hello");
        assertEquals(AiStep.Finish.TOOL_CALLS, first.finish());
        assertEquals("Checking", first.text());
        assertEquals(1, first.toolCalls().size());
        assertEquals("toolu_01", first.toolCalls().get(0).id());
        assertEquals("test_echo", first.toolCalls().get(0).name());
        assertEquals(Map.of("text", "hi"), first.toolCalls().get(0).arguments());

        AiStep second = session.submit(List.of(new AiToolOutput("toolu_01", "test_echo", "hi back", false)));
        assertEquals("done", second.text());

        Map<String, Object> body = server.seen.get(1).json();
        List<Object> messages = at(body, "messages");
        assertEquals(5, messages.size());
        assertEquals("assistant", at(messages, 3, "role"));
        assertEquals("the assistant content (thinking block included) is echoed back unchanged", firstContent,
                at(messages, 3, "content"));
        assertEquals("user", at(messages, 4, "role"));
        assertEquals(arr(obj("type", "tool_result", "tool_use_id", "toolu_01", "content", "hi back")),
                at(messages, 4, "content"));
    }

    @Test
    public void anthropicFlagsErrorToolResults() throws Exception {
        server.replyJson(obj("type", "message", "content", arr(obj("type", "tool_use", "id", "t1", "name", "test_echo",
                "input", obj())), "stop_reason", "tool_use"));
        server.replyJson(obj("type", "message", "content", arr(obj("type", "text", "text", "ok")), "stop_reason",
                "end_turn"));
        AiSession s = anthropic(KEY).open(ctx(List.of(echoTool())));
        s.start("x");
        s.submit(List.of(new AiToolOutput("t1", "test_echo", "it failed", true)));
        assertEquals(Boolean.TRUE, at(server.seen.get(1).json(), "messages", 4, "content", 0, "is_error"));
    }

    @Test
    public void anthropicStopReasonsMapToFinishes() throws Exception {
        for (Object[] c : new Object[][] {{"max_tokens", AiStep.Finish.LENGTH}, {"refusal", AiStep.Finish.BLOCKED},
                {"end_turn", AiStep.Finish.END}, {"stop_sequence", AiStep.Finish.END}}) {
            server.replyJson(obj("type", "message", "content", arr(obj("type", "text", "text", "t")), "stop_reason",
                    c[0]));
            assertEquals(c[0].toString(), c[1], anthropic(KEY).open(ctx(List.of())).start("x").finish());
        }
    }

    @Test
    public void anthropicHttpFailuresMapToKindsAndNeverEchoTheKey() throws Exception {
        server.reply(401, "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":"
                + "\"invalid x-api-key sk-ant-api03-SECRETSECRETSECRET1234\"}}");
        try {
            anthropic(KEY).open(ctx(List.of())).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.AUTH, e.kind());
            assertEquals(401, e.httpStatus());
            assertFalse(e.getMessage(), e.getMessage().contains("SECRETSECRET"));
            assertFalse(e.getMessage().contains(KEY));
        }
        server.reply(429, "{\"error\":{\"message\":\"slow\"}}", "retry-after", "7");
        try {
            anthropic(KEY).open(ctx(List.of())).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.RATE_LIMIT, e.kind());
            assertEquals(7, e.retryAfterSeconds());
        }
        server.reply(500, "oops");
        assertKind(AiProviderException.Kind.SERVER, anthropic(KEY));
        server.reply(529, "{\"error\":{\"message\":\"overloaded\"}}");
        assertKind(AiProviderException.Kind.SERVER, anthropic(KEY));
        server.reply(400, "{\"error\":{\"message\":\"model: nope not found\"}}");
        try {
            anthropic(KEY).open(ctx(List.of())).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.BAD_REQUEST, e.kind());
            assertTrue("the provider's own explanation is shown: " + e.getMessage(),
                    e.getMessage().contains("model: nope not found"));
        }
        server.reply(200, "this is not json");
        assertKind(AiProviderException.Kind.PROTOCOL, anthropic(KEY));
        server.replyJson(obj("type", "message", "content", "a string, not a list"));
        assertKind(AiProviderException.Kind.PROTOCOL, anthropic(KEY));
        server.replyJson(obj("type", "message", "content", arr(obj("type", "text", "text", "x")), "stop_reason",
                "tool_use"));
        assertKind(AiProviderException.Kind.PROTOCOL, anthropic(KEY));
    }

    @Test
    public void anthropicProbeListsModelsAndPages() {
        server.replyJson(obj("data", arr(obj("id", "claude-haiku-5-5", "type", "model")), "has_more", true, "last_id",
                "claude-haiku-5-5"));
        server.replyJson(obj("data", arr(obj("id", "claude-sonnet-5-5", "type", "model")), "has_more", false));
        AiProvider.ProbeResult found = anthropic(KEY).probe(Duration.ofSeconds(3));
        assertTrue(found.message(), found.ok());
        assertEquals(Boolean.TRUE, found.modelListed());
        MockApiServer.Seen first = server.seen.get(0);
        assertEquals("GET", first.method());
        assertEquals("/v1/models", first.path());
        assertEquals("limit=1000", first.query());
        assertEquals(KEY, first.header("x-api-key"));
        assertEquals("2023-06-01", first.header("anthropic-version"));
        assertEquals("limit=1000&after_id=claude-haiku-5-5", server.seen.get(1).query());

        server.replyJson(obj("data", arr(obj("id", "other")), "has_more", false));
        assertEquals(Boolean.FALSE, anthropic(KEY).probe(Duration.ofSeconds(3)).modelListed());

        server.reply(401, "{\"error\":{\"message\":\"bad key\"}}");
        AiProvider.ProbeResult bad = anthropic(KEY).probe(Duration.ofSeconds(3));
        assertFalse(bad.ok());
        assertTrue(bad.message(), bad.message().contains("rejected the API key"));
    }

    // ------------------------------------------------------------------------------------------ OpenAI Responses

    @Test
    public void openAiRequestFollowsTheDocumentedShape() throws Exception {
        server.replyJson(obj("id", "resp_1", "status", "completed", "output", arr(obj("type", "message", "role",
                "assistant", "content", arr(obj("type", "output_text", "text", "hi!"))))));
        AiStep step = openai().open(ctx(List.of(echoTool()))).start("hello");
        assertEquals("hi!", step.text());
        assertEquals(AiStep.Finish.END, step.finish());

        MockApiServer.Seen req = server.seen.get(0);
        assertEquals("POST", req.method());
        assertEquals("/v1/responses", req.path());
        assertEquals("Bearer " + KEY, req.header("authorization"));
        Map<String, Object> body = req.json();
        assertEquals("gpt-test", body.get("model"));
        assertEquals("SYSTEM PROMPT", body.get("instructions"));
        assertEquals(arr(obj("role", "user", "content", "earlier q"), obj("role", "assistant", "content", "earlier a"),
                obj("role", "user", "content", "hello")), body.get("input"));
        assertEquals("function", at(body, "tools", 0, "type"));
        assertEquals("test_echo", at(body, "tools", 0, "name"));
        assertEquals("object", at(body, "tools", 0, "parameters", "type"));
        assertEquals(Boolean.FALSE, at(body, "tools", 0, "strict"));
        assertEquals(256L, ((Number) body.get("max_output_tokens")).longValue());
        assertFalse(req.body().contains(KEY));
    }

    @Test
    public void openAiFunctionCallRoundTripEchoesOutputItems() throws Exception {
        Object reasoning = obj("type", "reasoning", "id", "rs_1", "summary", arr());
        Object functionCall = obj("type", "function_call", "id", "fc_1", "call_id", "call_1", "name", "test_echo",
                "arguments", "{\"text\":\"hi\"}", "status", "completed");
        server.replyJson(obj("status", "completed", "output", arr(reasoning, functionCall)));
        server.replyJson(obj("status", "completed", "output", arr(obj("type", "message", "content",
                arr(obj("type", "output_text", "text", "done"))))));

        AiSession s = openai().open(ctx(List.of(echoTool())));
        AiStep first = s.start("hello");
        assertEquals(AiStep.Finish.TOOL_CALLS, first.finish());
        assertEquals("call_1", first.toolCalls().get(0).id());
        assertEquals(Map.of("text", "hi"), first.toolCalls().get(0).arguments());
        assertNull(first.toolCalls().get(0).argumentsError());

        assertEquals("done", s.submit(List.of(new AiToolOutput("call_1", "test_echo", "hi back", false))).text());
        List<Object> input = at(server.seen.get(1).json(), "input");
        assertEquals(6, input.size());
        assertEquals(reasoning, input.get(3));
        assertEquals(functionCall, input.get(4));
        assertEquals(obj("type", "function_call_output", "call_id", "call_1", "output", "hi back"), input.get(5));
    }

    @Test
    public void openAiBadToolArgumentsAreFlaggedNotGuessed() throws Exception {
        server.replyJson(obj("status", "completed", "output", arr(obj("type", "function_call", "call_id", "c", "name",
                "test_echo", "arguments", "{not json"))));
        AiStep step = openai().open(ctx(List.of(echoTool()))).start("x");
        assertTrue(step.toolCalls().get(0).arguments().isEmpty());
        assertTrue(step.toolCalls().get(0).argumentsError() != null);
    }

    @Test
    public void openAiStatusesMapToFinishesAndFailures() throws Exception {
        server.replyJson(obj("status", "incomplete", "incomplete_details", obj("reason", "max_output_tokens"),
                "output", arr(obj("type", "message", "content", arr(obj("type", "output_text", "text", "par"))))));
        assertEquals(AiStep.Finish.LENGTH, openai().open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("status", "incomplete", "incomplete_details", obj("reason", "content_filter"),
                "output", arr()));
        assertEquals(AiStep.Finish.BLOCKED, openai().open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("status", "completed", "output", arr(obj("type", "message", "content",
                arr(obj("type", "refusal", "refusal", "I can't help with that."))))));
        AiStep refused = openai().open(ctx(List.of())).start("x");
        assertEquals(AiStep.Finish.BLOCKED, refused.finish());
        assertEquals("I can't help with that.", refused.text());
        server.replyJson(obj("status", "failed", "error", obj("message", "the model is down"), "output", arr()));
        assertKind(AiProviderException.Kind.SERVER, openai());
        server.replyJson(obj("status", "completed"));
        assertKind(AiProviderException.Kind.PROTOCOL, openai());
        server.reply(401, "{\"error\":{\"message\":\"Incorrect API key provided: sk-proj-ABCDEFGHIJKLMNOP\"}}");
        try {
            openai().open(ctx(List.of())).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.AUTH, e.kind());
            assertFalse(e.getMessage(), e.getMessage().contains("ABCDEFGHIJKLMNOP"));
        }
    }

    @Test
    public void openAiProbeListsModels() {
        server.replyJson(obj("object", "list", "data", arr(obj("id", "gpt-test", "object", "model"))));
        AiProvider.ProbeResult r = openai().probe(Duration.ofSeconds(3));
        assertTrue(r.ok());
        assertEquals(Boolean.TRUE, r.modelListed());
        assertEquals("GET", server.seen.get(0).method());
        assertEquals("/v1/models", server.seen.get(0).path());
        assertEquals("Bearer " + KEY, server.seen.get(0).header("authorization"));
        server.reply(401, "{\"error\":{\"message\":\"nope\"}}");
        assertFalse(openai().probe(Duration.ofSeconds(3)).ok());
    }

    // ------------------------------------------------------------------------------------------ Chat Completions

    @Test
    public void chatCompletionsRequestFollowsTheDocumentedShape() throws Exception {
        server.replyJson(obj("choices", arr(obj("index", 0, "message", obj("role", "assistant", "content", "hi!"),
                "finish_reason", "stop"))));
        AiStep step = compat(KEY).open(ctx(List.of(echoTool()))).start("hello");
        assertEquals("hi!", step.text());

        MockApiServer.Seen req = server.seen.get(0);
        assertEquals("/v1/chat/completions", req.path());
        assertEquals("Bearer " + KEY, req.header("authorization"));
        Map<String, Object> body = req.json();
        assertEquals("local-model", body.get("model"));
        assertEquals(arr(obj("role", "system", "content", "SYSTEM PROMPT"), obj("role", "user", "content", "earlier q"),
                obj("role", "assistant", "content", "earlier a"), obj("role", "user", "content", "hello")),
                body.get("messages"));
        assertEquals("function", at(body, "tools", 0, "type"));
        assertEquals("test_echo", at(body, "tools", 0, "function", "name"));
        assertEquals("object", at(body, "tools", 0, "function", "parameters", "type"));
        assertEquals(256L, ((Number) body.get("max_tokens")).longValue());
    }

    @Test
    public void chatCompletionsNeedsNoKeyForLocalServers() throws Exception {
        server.replyJson(obj("choices", arr(obj("message", obj("content", "ok"), "finish_reason", "stop"))));
        compat("").open(ctx(List.of())).start("x");
        assertNull(server.seen.get(0).header("authorization"));
    }

    @Test
    public void chatCompletionsToolCallRoundTrip() throws Exception {
        Object toolCalls = arr(obj("id", "call_abc", "type", "function", "function", obj("name", "test_echo",
                "arguments", "{\"text\":\"hi\"}")));
        server.replyJson(obj("choices", arr(obj("message", obj("role", "assistant", "content", null, "tool_calls",
                toolCalls), "finish_reason", "tool_calls"))));
        server.replyJson(obj("choices", arr(obj("message", obj("role", "assistant", "content", "done"),
                "finish_reason", "stop"))));
        AiSession s = compat(KEY).open(ctx(List.of(echoTool())));
        AiStep first = s.start("hello");
        assertEquals(AiStep.Finish.TOOL_CALLS, first.finish());
        assertEquals("call_abc", first.toolCalls().get(0).id());
        assertEquals(Map.of("text", "hi"), first.toolCalls().get(0).arguments());
        assertEquals("done", s.submit(List.of(new AiToolOutput("call_abc", "test_echo", "hi back", false))).text());

        List<Object> messages = at(server.seen.get(1).json(), "messages");
        assertEquals(6, messages.size());
        assertEquals("assistant", at(messages, 4, "role"));
        assertEquals(toolCalls, at(messages, 4, "tool_calls"));
        assertEquals(obj("role", "tool", "tool_call_id", "call_abc", "content", "hi back"), messages.get(5));
    }

    @Test
    public void chatCompletionsFinishReasonsAndLenientServers() throws Exception {
        server.replyJson(obj("choices", arr(obj("message", obj("content", "cut"), "finish_reason", "length"))));
        assertEquals(AiStep.Finish.LENGTH, compat(KEY).open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("choices", arr(obj("message", obj("content", ""), "finish_reason", "content_filter"))));
        assertEquals(AiStep.Finish.BLOCKED, compat(KEY).open(ctx(List.of())).start("x").finish());
        // some local servers say "stop" even when they return tool calls: the calls win
        server.replyJson(obj("choices", arr(obj("message", obj("content", null, "tool_calls", arr(obj("id", "1", "type",
                "function", "function", obj("name", "test_echo", "arguments", "{}")))), "finish_reason", "stop"))));
        assertEquals(AiStep.Finish.TOOL_CALLS, compat(KEY).open(ctx(List.of(echoTool()))).start("x").finish());
        server.replyJson(obj("choices", arr()));
        assertKind(AiProviderException.Kind.PROTOCOL, compat(KEY));
    }

    @Test
    public void chatCompletionsProbeIsLenientAboutMissingModelLists() {
        server.reply(404, "not found");
        AiProvider.ProbeResult none = compat(KEY).probe(Duration.ofSeconds(3));
        assertTrue(none.ok());
        assertNull("could not be verified", none.modelListed());
        server.replyJson(obj("data", arr(obj("id", "other-model"))));
        assertEquals(Boolean.FALSE, compat(KEY).probe(Duration.ofSeconds(3)).modelListed());
        server.reply(401, "{}");
        assertFalse(compat(KEY).probe(Duration.ofSeconds(3)).ok());
    }

    // ------------------------------------------------------------------------------------------ Gemini

    @Test
    public void geminiRequestFollowsTheDocumentedShape() throws Exception {
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text", "hi!"))),
                "finishReason", "STOP"))));
        Map<String, Object> messy = obj("$schema", "http://json-schema.org/draft-07/schema#", "type", "object",
                "additionalProperties", false, "properties", obj("text", obj("type", "string", "description", "t",
                "default", "x", "title", "Text"), "mode", obj("type", "integer", "enum", arr(1L, 2L))),
                "required", arr("text", "ghost"));
        AiStep step = gemini("gemini-test").open(ctx(List.of(new AiToolSpec("test_echo", "Echo", messy))))
                .start("hello");
        assertEquals("hi!", step.text());
        assertEquals(AiStep.Finish.END, step.finish());

        MockApiServer.Seen req = server.seen.get(0);
        assertEquals("/v1beta/models/gemini-test:generateContent", req.path());
        assertNull("the key is sent as a header, never in the URL", req.query());
        assertEquals(KEY, req.header("x-goog-api-key"));
        assertFalse(req.body().contains(KEY));
        Map<String, Object> body = req.json();
        assertEquals("SYSTEM PROMPT", at(body, "systemInstruction", "parts", 0, "text"));
        assertEquals(arr(obj("role", "user", "parts", arr(obj("text", "earlier q"))),
                obj("role", "model", "parts", arr(obj("text", "earlier a"))),
                obj("role", "user", "parts", arr(obj("text", "hello")))), body.get("contents"));
        assertEquals("test_echo", at(body, "tools", 0, "functionDeclarations", 0, "name"));
        Map<String, Object> params = at(body, "tools", 0, "functionDeclarations", 0, "parameters");
        assertEquals("object", params.get("type"));
        assertFalse(params.containsKey("additionalProperties") || params.containsKey("$schema"));
        assertEquals("the unsupported keywords are dropped", obj("type", "string", "description", "t"),
                at(params, "properties", "text"));
        // Gemini documents "enum" for STRING fields only, so an integer field keeps its type and lists its choices
        assertFalse(((Map<?, ?>) at(params, "properties", "mode")).containsKey("enum"));
        assertEquals("integer", at(params, "properties", "mode", "type"));
        assertEquals("Allowed values: 1, 2.", at(params, "properties", "mode", "description"));
        assertEquals("a required name that is not a property is removed", arr("text"), params.get("required"));
        assertEquals(256L, ((Number) at(body, "generationConfig", "maxOutputTokens")).longValue());
    }

    @Test
    public void geminiFunctionCallRoundTripEchoesTheModelContentWithItsSignature() throws Exception {
        Object modelContent = obj("role", "model", "parts", arr(obj("functionCall", obj("name", "test_echo", "args",
                obj("text", "hi")), "thoughtSignature", "sig-xyz")));
        server.replyJson(obj("candidates", arr(obj("content", modelContent, "finishReason", "STOP"))));
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text", "done"))),
                "finishReason", "STOP"))));
        AiSession s = gemini("gemini-test").open(ctx(List.of(echoTool())));
        AiStep first = s.start("hello");
        assertEquals(AiStep.Finish.TOOL_CALLS, first.finish());
        assertNull("this provider sent no call id", first.toolCalls().get(0).id());
        assertEquals(Map.of("text", "hi"), first.toolCalls().get(0).arguments());

        assertEquals("done", s.submit(List.of(new AiToolOutput(null, "test_echo", "hi back", false))).text());
        List<Object> contents = at(server.seen.get(1).json(), "contents");
        assertEquals(5, contents.size());
        assertEquals("the model's content, thought signature included, is echoed back unchanged", modelContent,
                contents.get(3));
        assertEquals(obj("role", "user", "parts", arr(obj("functionResponse", obj("name", "test_echo", "response",
                obj("result", "hi back"))))), contents.get(4));
    }

    @Test
    public void geminiFunctionResponsesCarryIdsAndErrors() throws Exception {
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("functionCall",
                obj("name", "test_echo", "id", "fc-9", "args", obj())))), "finishReason", "STOP"))));
        server.replyJson(obj("candidates", arr(obj("content", obj("parts", arr(obj("text", "ok"))), "finishReason",
                "STOP"))));
        AiSession s = gemini("gemini-test").open(ctx(List.of(echoTool())));
        assertEquals("fc-9", s.start("x").toolCalls().get(0).id());
        s.submit(List.of(new AiToolOutput("fc-9", "test_echo", "boom", true)));
        assertEquals(obj("functionResponse", obj("name", "test_echo", "id", "fc-9", "response", obj("error", "boom"))),
                at(server.seen.get(1).json(), "contents", 4, "parts", 0));
    }

    @Test
    public void geminiBlocksAndLengthsAndThoughts() throws Exception {
        server.replyJson(obj("promptFeedback", obj("blockReason", "SAFETY")));
        assertEquals(AiStep.Finish.BLOCKED, gemini("gemini-test").open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text", "x"))),
                "finishReason", "SAFETY"))));
        assertEquals(AiStep.Finish.BLOCKED, gemini("gemini-test").open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text", "par"))),
                "finishReason", "MAX_TOKENS"))));
        assertEquals(AiStep.Finish.LENGTH, gemini("gemini-test").open(ctx(List.of())).start("x").finish());
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text",
                "private thoughts", "thought", true), obj("text", "answer"))), "finishReason", "STOP"))));
        assertEquals("answer", gemini("gemini-test").open(ctx(List.of())).start("x").text());
        server.replyJson(obj("candidates", arr()));
        assertKind(AiProviderException.Kind.PROTOCOL, gemini("gemini-test"));
    }

    @Test
    public void geminiModelPrefixAndParameterlessTools() throws Exception {
        server.replyJson(obj("candidates", arr(obj("content", obj("role", "model", "parts", arr(obj("text", "k"))),
                "finishReason", "STOP"))));
        AiToolSpec noArgs = new AiToolSpec("test_time", "No parameters", Tools.schema().build());
        gemini("models/gemini-test").open(ctx(List.of(noArgs))).start("x");
        assertEquals("/v1beta/models/gemini-test:generateContent", server.seen.get(0).path());
        Map<String, Object> decl = at(server.seen.get(0).json(), "tools", 0, "functionDeclarations", 0);
        assertFalse("Gemini rejects an empty parameter object, so it is omitted", decl.containsKey("parameters"));
    }

    @Test
    public void geminiProbeListsModelsAndPages() {
        server.replyJson(obj("models", arr(obj("name", "models/other")), "nextPageToken", "tok1"));
        server.replyJson(obj("models", arr(obj("name", "models/gemini-test", "baseModelId", "gemini-test"))));
        AiProvider.ProbeResult r = gemini("gemini-test").probe(Duration.ofSeconds(3));
        assertTrue(r.ok());
        assertEquals(Boolean.TRUE, r.modelListed());
        assertEquals("/v1beta/models", server.seen.get(0).path());
        assertEquals("pageSize=1000", server.seen.get(0).query());
        assertEquals(KEY, server.seen.get(0).header("x-goog-api-key"));
        assertEquals("pageSize=1000&pageToken=tok1", server.seen.get(1).query());
        server.reply(403, "{\"error\":{\"message\":\"API key not valid\"}}");
        assertFalse(gemini("gemini-test").probe(Duration.ofSeconds(3)).ok());
    }

    // ------------------------------------------------------------------------------------------ HTTP client rules

    @Test
    public void plainHttpToARemoteHostIsRefusedBeforeAnyConnection() {
        try {
            HTTP.get(URI.create("http://api.example.invalid/v1/models"), Map.of("x-api-key", KEY),
                    Duration.ofSeconds(2));
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.CONFIG, e.kind());
            assertFalse(e.getMessage().contains(KEY));
        }
    }

    @Test
    public void redirectsAreNeverFollowedSoTheKeyCannotLeaveForAnotherHost() throws Exception {
        try (MockApiServer elsewhere = new MockApiServer()) {
            server.reply(302, "", "Location", elsewhere.base() + "/steal");
            try {
                anthropic(KEY).open(ctx(List.of())).start("x");
                fail();
            } catch (AiProviderException e) {
                assertEquals(AiProviderException.Kind.PROTOCOL, e.kind());
                assertTrue(e.getMessage(), e.getMessage().contains("redirect"));
            }
            assertTrue("the other host was never contacted", elsewhere.seen.isEmpty());
        }
    }

    @Test
    public void oversizedAnswersAreDropped() {
        server.reply(200, "{\"x\":\"" + "a".repeat(80 * 1024) + "\"}");
        assertKind(AiProviderException.Kind.PROTOCOL, anthropic(KEY));
    }

    @Test
    public void aSlowProviderTimesOut() {
        server.replyAfter(1500, 200, "{}");
        AiProvider p = anthropic(KEY);
        try {
            p.open(new AiProvider.Context("", List.of(), List.of(), 16, Duration.ofMillis(300))).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.TIMEOUT, e.kind());
        }
    }

    @Test
    public void anUnreachableProviderIsANetworkErrorWithoutTheKey() {
        int closedPort = TestSupport.freePort();
        AiProvider p = new AnthropicProvider(new ProviderSettings("c", "anthropic", "http://127.0.0.1:" + closedPort,
                "m", KEY, "test"), HTTP);
        try {
            p.open(ctx(List.of())).start("x");
            fail();
        } catch (AiProviderException e) {
            assertEquals(AiProviderException.Kind.NETWORK, e.kind());
            assertFalse(e.getMessage().contains(KEY));
        }
    }

    @Test
    public void theFactoryBuildsTheAdapterOfTheConfiguredType() {
        assertTrue(AiProviders.create(new ProviderSettings("a", "anthropic", "https://x", "m", "k", ""), HTTP)
                instanceof AnthropicProvider);
        assertTrue(AiProviders.create(new ProviderSettings("a", "openai", "https://x", "m", "k", ""), HTTP)
                instanceof OpenAiResponsesProvider);
        assertTrue(AiProviders.create(new ProviderSettings("a", "gemini", "https://x", "m", "k", ""), HTTP)
                instanceof GeminiProvider);
        assertTrue(AiProviders.create(new ProviderSettings("a", "openai-compatible", "https://x", "m", "", ""), HTTP)
                instanceof OpenAiChatCompletionsProvider);
        try {
            AiProviders.create(new ProviderSettings("a", "mystery", "https://x", "m", "k", ""), HTTP);
            fail();
        } catch (IllegalArgumentException expected) {
            // unknown types are rejected
        }
    }
}
