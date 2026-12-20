package vn.uiacat.umcp.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.IssuedCredentials;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.spi.AdminNotifier;

/**
 * A stand-alone connector for the end-to-end test with the official MCP client libraries (see
 * {@code scripts/e2e}). It runs the real core and gateway with the protocol-test tools and a stand-in main thread.
 * It is test tooling: it is not part of the plugin, and what it serves is not Minecraft data.
 *
 * <p>Control: one command per line on stdin ({@code regenerate|revoke <token|endpoint|all>}, {@code approve <id>},
 * {@code deny <id>}, {@code restart}, {@code quit}); one JSON line per answer on stdout. Plain-text credentials are
 * printed here only because this process exists for tests.
 */
public final class HarnessMain {
    private HarnessMain() {
    }

    private static UmcpCore core;
    private static Path dir;
    private static TestSupport.FakeMainThread main;
    private static List<Object> overrides;

    public static void main(String[] args) throws Exception {
        int port = TestSupport.freePort();
        dir = Files.createTempDirectory("umcp-e2e-");
        overrides = new ArrayList<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (args[i].equals("--port")) {
                port = Integer.parseInt(args[i + 1]);
            } else if (args[i].equals("--set")) {
                String[] kv = args[i + 1].split("=", 2);
                Object value = kv[1].equals("true") || kv[1].equals("false") ? (Object) Boolean.parseBoolean(kv[1])
                        : kv[1].matches("\\d+") ? (Object) Integer.parseInt(kv[1]) : kv[1];
                overrides.add(kv[0]);
                overrides.add(value);
            }
        }
        overrides.add("server.port");
        overrides.add(port);
        main = new TestSupport.FakeMainThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (core != null) {
                core.stop();
            }
            TestSupport.deleteTree(dir);
        }));

        boot();
        Optional<CredentialService.Reveal> reveal = core.takeReveal();
        say(Json.obj("event", "ready", "port", port, "token", reveal.map(CredentialService.Reveal::token).orElse(null),
                "endpoint", reveal.map(CredentialService.Reveal::endpointId).orElse(null)));

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            String[] cmd = line.trim().split("\\s+");
            if (cmd.length == 0 || cmd[0].isEmpty()) {
                continue;
            }
            try {
                switch (cmd[0]) {
                    case "regenerate": {
                        RotateScope scope = RotateScope.parse(cmd.length > 1 ? cmd[1] : null, RotateScope.ALL);
                        if (scope == null) {
                            say(Json.obj("event", "error", "message", "unknown scope"));
                            break;
                        }
                        IssuedCredentials c = core.regenerate(scope, "e2e", false);
                        say(Json.obj("event", "regenerated", "token", c.token(), "endpoint", c.endpointId()));
                        break;
                    }
                    case "revoke": {
                        RotateScope scope = RotateScope.parse(cmd.length > 1 ? cmd[1] : null, RotateScope.ALL);
                        if (scope == null) {
                            say(Json.obj("event", "error", "message", "unknown scope"));
                            break;
                        }
                        core.revoke(scope, "e2e");
                        say(Json.obj("event", "revoked"));
                        break;
                    }
                    case "approve":
                        say(Json.obj("event", "approved", "ok", core.pending().approve(cmd[1], "e2e-admin") != null));
                        break;
                    case "deny":
                        say(Json.obj("event", "denied", "ok", core.pending().deny(cmd[1], "e2e-admin") != null));
                        break;
                    case "metrics": {
                        Metrics m = core.metrics();
                        say(Json.obj("event", "metrics", "requests", m.requests.sum(), "authFailures",
                                m.authFailures.sum(), "sessionsCreated", m.sessionsCreated.sum(), "sessionsCut",
                                m.sessionsCut.sum(), "toolCalls", m.toolCalls.sum(), "toolErrors", m.toolErrors.sum(),
                                "sessions", core.sessions().count()));
                        break;
                    }
                    case "pending":
                        say(Json.obj("event", "pending", "count", core.pending().list().size()));
                        break;
                    case "restart":
                        core.stop();
                        boot();
                        say(Json.obj("event", "restarted", "endpoint", core.credentials().current().endpointId()));
                        break;
                    case "quit":
                        say(Json.obj("event", "bye"));
                        return;
                    default:
                        say(Json.obj("event", "error", "message", "unknown command"));
                }
            } catch (Exception e) {
                say(Json.obj("event", "error", "message", String.valueOf(e)));
            }
        }
    }

    private static void boot() {
        List<Object> all = new ArrayList<>(Arrays.asList("server.host", "127.0.0.1", "auth.mode", "bearer",
                "auth.endpoint-mode", "dynamic", "tools.groups.world.enabled", true, "tools.timeout-ms", 3000,
                "server.trusted-proxies", List.of(), "security.rate-limit.per-ip-burst", 1000,
                "security.rate-limit.per-ip-per-minute", 100000, "tools.calls-per-minute", 100000));
        all.addAll(overrides);
        UmcpSettings settings = UmcpSettings.parse(ConfigSource.ofMap(TestSupport.cfg(all.toArray())), n -> null);
        AdminNotifier notifier = new AdminNotifier() {
            @Override
            public void confirmationRequested(String id, String tool, String preview, String origin, long ttl) {
                say(Json.obj("event", "confirmation", "id", id, "tool", tool));
            }

            @Override
            public void securityAlert(String message) {
                say(Json.obj("event", "alert", "message", message));
            }
        };
        core = new UmcpCore(dir, UmcpLogger.silent(), main, notifier, "e2e", Clock.systemUTC());
        for (Tool t : TestSupport.testTools()) {
            core.tools().register(t);
        }
        UmcpCore.StartReport report = core.start(settings);
        if (!report.ok()) {
            say(Json.obj("event", "error", "message", "start failed: " + report.errors()));
            System.exit(2);
        }
    }

    private static synchronized void say(Map<String, Object> event) {
        System.out.println(Json.write(event));
        System.out.flush();
    }
}
