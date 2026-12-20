package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static vn.uiacat.umcp.core.TestSupport.call;
import static vn.uiacat.umcp.core.TestSupport.handshake;
import static vn.uiacat.umcp.core.TestSupport.initializeBody;
import static vn.uiacat.umcp.core.TestSupport.listTools;
import static vn.uiacat.umcp.core.TestSupport.post;
import static vn.uiacat.umcp.core.TestSupport.toolIsError;
import static vn.uiacat.umcp.core.TestSupport.toolText;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.TestSupport.Response;
import vn.uiacat.umcp.core.json.Json;

/** Several AI clients at once, slow tools, a stalled main thread and floods: the server must stay responsive. */
public class ConcurrencyTest {

    @Test
    public void manyClientsAtOnceEachKeepTheirOwnSession() throws Exception {
        try (Harness h = Harness.start()) {
            int clients = 12;
            ExecutorService pool = Executors.newFixedThreadPool(clients);
            try {
                List<Future<String[]>> futures = new ArrayList<>();
                for (int i = 0; i < clients; i++) {
                    final int n = i;
                    futures.add(pool.submit(() -> {
                        String sid = handshake(h.url(), h.token);
                        Response r = call(h.url(), h.token, sid, 3, "test_echo", Json.obj("text", "client-" + n));
                        return new String[]{sid, toolText(r)};
                    }));
                }
                Set<String> sessions = new HashSet<>();
                for (int i = 0; i < clients; i++) {
                    String[] got = futures.get(i).get(30, TimeUnit.SECONDS);
                    sessions.add(got[0]);
                    assertTrue("client " + i + " got its own answer: " + got[1], got[1].contains("client-" + i + "\""));
                }
                assertEquals("every client has its own session", clients, sessions.size());
                assertEquals(clients, h.core.sessions().count());
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    public void slowToolCallsDoNotStallTheGameThread() throws Exception {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            AtomicBoolean stop = new AtomicBoolean();
            AtomicLong worstNanos = new AtomicLong();
            Thread ticker = new Thread(() -> {
                while (!stop.get()) {
                    long t0 = System.nanoTime();
                    try {
                        h.main.submit(() -> 0).get(5, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        worstNanos.set(Long.MAX_VALUE);
                        return;
                    }
                    worstNanos.accumulateAndGet(System.nanoTime() - t0, Math::max);
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "test-ticker");
            ticker.start();
            ExecutorService pool = Executors.newFixedThreadPool(10);
            try {
                List<Future<Response>> calls = new ArrayList<>();
                for (int i = 0; i < 10; i++) {
                    final int n = i;
                    calls.add(pool.submit(() -> call(h.url(), h.token, sid, 100 + n, "test_slow",
                            Json.obj("ms", 500L, "text", "slow-" + n))));
                }
                for (int i = 0; i < 10; i++) {
                    Response r = calls.get(i).get(30, TimeUnit.SECONDS);
                    assertFalse("call " + i + ": " + r.body(), toolIsError(r));
                    assertTrue(toolText(r).contains("slow-" + i));
                }
            } finally {
                stop.set(true);
                ticker.join(2000);
                pool.shutdownNow();
            }
            long worstMs = worstNanos.get() / 1_000_000L;
            assertTrue("the game thread was kept waiting " + worstMs + " ms by network work", worstMs < 150);
        }
    }

    @Test
    public void aStalledMainThreadTimesOutAndTheGatewayStaysResponsive() throws Exception {
        try (Harness h = Harness.start("tools.timeout-ms", 1000)) {
            String sid = handshake(h.url(), h.token);
            long start = System.nanoTime();
            CompletableFuture<Response> blocked = CompletableFuture.supplyAsync(() -> call(h.url(), h.token, sid, 3,
                    "test_block_main", Json.obj("ms", 3000L)));
            Thread.sleep(250);
            long t0 = System.nanoTime();
            Response list = listTools(h.url(), h.token, sid);
            long listMs = (System.nanoTime() - t0) / 1_000_000L;
            assertEquals(200, list.status());
            assertTrue("tools/list answered in " + listMs + " ms while the main thread was stuck", listMs < 500);

            Response r = blocked.get(10, TimeUnit.SECONDS);
            long totalMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(toolIsError(r));
            assertTrue(toolText(r), toolText(r).contains("Timed out"));
            assertTrue("the call gave up after about the timeout, not after the stall: " + totalMs + " ms",
                    totalMs < 2600);

            Thread.sleep(2200); // let the simulated stall end
            Response ok = call(h.url(), h.token, sid, 4, "test_echo", Json.obj("text", "recovered"));
            assertFalse(toolIsError(ok));
        }
    }

    @Test
    public void aFloodOfAnonymousRequestsDoesNotBreakTheServer() throws Exception {
        try (Harness h = Harness.start()) {
            ExecutorService pool = Executors.newFixedThreadPool(16);
            try {
                List<Future<Integer>> results = new ArrayList<>();
                for (int i = 0; i < 600; i++) {
                    final int n = i;
                    results.add(pool.submit(() -> n % 3 == 0 ? post(h.base() + "/not/the/endpoint/" + n, null, "{}")
                            .status() : post(h.url(), null, initializeBody()).status()));
                }
                int throttled = 0;
                for (Future<Integer> f : results) {
                    int status = f.get(60, TimeUnit.SECONDS);
                    assertTrue("unexpected status " + status, status == 401 || status == 404 || status == 429);
                    if (status == 429) {
                        throttled++;
                    }
                }
                assertTrue("the flood was throttled", throttled > 100);
            } finally {
                pool.shutdownNow();
            }
            Thread.sleep(2500); // the per-address bucket refills
            assertEquals("the server still serves valid clients after the flood", 200,
                    post(h.url(), h.token, initializeBody()).status());
            long httpThreads = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().startsWith("umcp-http")).count();
            assertTrue("the worker pool is bounded: " + httpThreads, httpThreads <= 16);
        }
    }

    @Test
    public void sseStreamsPerAddressAreCapped() throws Exception {
        try (Harness h = Harness.start()) {
            List<TestSupport.SseClient> open = new ArrayList<>();
            try {
                int accepted = 0;
                for (int i = 0; i < 12; i++) {
                    TestSupport.SseClient c = new TestSupport.SseClient(h.url(h.endpointId, "/sse"), h.token);
                    open.add(c);
                    TestSupport.SseEvent e = c.next(3);
                    if (e != null && e.name().equals("endpoint")) {
                        accepted++;
                    }
                }
                assertTrue("a client cannot open unlimited streams: " + accepted, accepted <= 8);
                assertTrue(accepted >= 6);
            } finally {
                open.forEach(TestSupport.SseClient::close);
            }
        }
    }
}
