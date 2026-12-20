package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** The queueing rules between worker threads and the main thread, with a fake main thread. */
public class GameThreadTest {
    /** A main thread that runs queued tasks only when the test says "tick". */
    private static final class FakeMain implements PaperGameThread.MainThread {
        private final List<Runnable> queue = new ArrayList<>();
        private volatile Thread mainThread = Thread.currentThread();
        private volatile boolean refuse;
        private volatile Runnable beforeNextCheck;

        @Override
        public boolean isMainThread() {
            Runnable hook = beforeNextCheck;
            if (hook != null) {
                beforeNextCheck = null;
                hook.run(); // "something else happens right now", e.g. the plugin is disabled
            }
            return Thread.currentThread() == mainThread;
        }

        @Override
        public synchronized void execute(Runnable task) {
            if (refuse) {
                throw new IllegalStateException("plugin disabled");
            }
            queue.add(task);
        }

        synchronized int queued() {
            return queue.size();
        }

        void tick() {
            List<Runnable> now;
            synchronized (this) {
                now = new ArrayList<>(queue);
                queue.clear();
            }
            now.forEach(Runnable::run);
        }
    }

    /** Runs the body on a thread that is not the main thread and waits for it. */
    private static void offMain(Runnable body) throws InterruptedException {
        Thread t = new Thread(body);
        t.start();
        t.join();
    }

    @Test
    public void aTaskFromAnotherThreadRunsOnlyOnTheNextTick() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        List<CompletableFuture<String>> got = new ArrayList<>();
        AtomicInteger ranOn = new AtomicInteger();
        offMain(() -> got.add(gt.submit(() -> {
            ranOn.set(main.isMainThread() ? 1 : 2);
            return "done";
        })));
        assertFalse("nothing runs before the tick", got.get(0).isDone());
        assertEquals(1, main.queued());
        main.tick();
        assertEquals("done", got.get(0).get(1, TimeUnit.SECONDS));
        assertEquals("it ran on the main thread", 1, ranOn.get());
    }

    @Test
    public void aTaskFromTheMainThreadRunsAtOnceWithoutQueueing() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        CompletableFuture<Integer> f = gt.submit(() -> 42);
        assertTrue(f.isDone());
        assertEquals(Integer.valueOf(42), f.get());
        assertEquals(0, main.queued());
    }

    @Test
    public void aCallerWhoGaveUpCausesNoWork() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        AtomicInteger touched = new AtomicInteger();
        List<CompletableFuture<Integer>> got = new ArrayList<>();
        offMain(() -> got.add(gt.submit(touched::incrementAndGet)));
        got.get(0).cancel(true); // what ToolContext does after its timeout
        main.tick();
        assertEquals("the world is not touched for a caller that left", 0, touched.get());
    }

    @Test
    public void aFailureInTheTaskReachesTheCaller() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        IllegalArgumentException boom = new IllegalArgumentException("bad block");
        List<CompletableFuture<Object>> got = new ArrayList<>();
        offMain(() -> got.add(gt.submit(() -> {
            throw boom;
        })));
        main.tick();
        try {
            got.get(0).get(1, TimeUnit.SECONDS);
            fail("must fail");
        } catch (ExecutionException e) {
            assertSame(boom, e.getCause());
        }
    }

    @Test
    public void aPlatformThatRefusesTasksFailsTheFutureAtOnce() throws Exception {
        FakeMain main = new FakeMain();
        main.refuse = true;
        PaperGameThread gt = new PaperGameThread(main);
        List<CompletableFuture<String>> got = new ArrayList<>();
        offMain(() -> got.add(gt.submit(() -> "x")));
        assertTrue(got.get(0).isCompletedExceptionally());
    }

    @Test
    public void shutdownFailsWaitingTasksNowAndRefusesNewOnes() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        AtomicInteger ran = new AtomicInteger();
        List<CompletableFuture<Integer>> waiting = new ArrayList<>();
        offMain(() -> {
            waiting.add(gt.submit(ran::incrementAndGet));
            waiting.add(gt.submit(ran::incrementAndGet));
        });
        assertFalse(waiting.get(0).isDone());
        gt.shutdown();
        for (CompletableFuture<Integer> f : waiting) {
            assertTrue("a waiting caller must not have to run into its timeout", f.isCompletedExceptionally());
        }
        main.tick(); // the platform still holds the queued tasks; they must find their futures done
        assertEquals(0, ran.get());
        List<CompletableFuture<Integer>> late = new ArrayList<>();
        offMain(() -> late.add(gt.submit(ran::incrementAndGet)));
        assertTrue(late.get(0).isCompletedExceptionally());
        assertEquals("not even a task from the main thread runs any more", 0, main.queued());
        assertTrue(gt.submit(ran::incrementAndGet).isCompletedExceptionally());
        assertEquals(0, ran.get());
    }

    @Test
    public void aShutdownInTheMiddleOfASubmitIsNotMissed() throws Exception {
        FakeMain main = new FakeMain();
        PaperGameThread gt = new PaperGameThread(main);
        main.beforeNextCheck = gt::shutdown; // runs after submit() accepted the task but before it was queued
        AtomicInteger ran = new AtomicInteger();
        List<CompletableFuture<Integer>> got = new ArrayList<>();
        offMain(() -> got.add(gt.submit(ran::incrementAndGet)));
        assertTrue("the caller must be told now, not after its timeout", got.get(0).isCompletedExceptionally());
        assertEquals("and nothing is left queued for the main thread", 0, main.queued());
        main.tick();
        assertEquals(0, ran.get());
    }

    @Test
    public void noCallerIsLeftHangingWhenShutdownRacesWithSubmits() throws Exception {
        for (int round = 0; round < 20; round++) {
            FakeMain main = new FakeMain();
            PaperGameThread gt = new PaperGameThread(main);
            int threads = 8;
            CountDownLatch start = new CountDownLatch(1);
            List<CompletableFuture<Integer>> all = java.util.Collections.synchronizedList(new ArrayList<>());
            List<Thread> workers = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Thread t = new Thread(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    for (int k = 0; k < 50; k++) {
                        all.add(gt.submit(() -> 1));
                    }
                });
                t.start();
                workers.add(t);
            }
            start.countDown();
            gt.shutdown();
            for (Thread t : workers) {
                t.join();
            }
            main.tick(); // whatever the platform still had queued
            for (CompletableFuture<Integer> f : all) {
                assertTrue("every future ends: it ran or it failed, never hangs", f.isDone());
            }
        }
    }
}
