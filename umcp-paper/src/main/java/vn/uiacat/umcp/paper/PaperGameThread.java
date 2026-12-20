package vn.uiacat.umcp.paper;

import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import vn.uiacat.umcp.core.spi.GameThread;

/**
 * The bridge to Paper's main thread. Worker threads (HTTP, AI chat) call {@link #submit}; the task is queued for the
 * next tick. The caller waits with a timeout (see {@code ToolContext}), so a laggy or stopping server can delay a tool
 * call but never block the game loop or leak a stuck thread.
 *
 * <p>This class holds only the queueing rules and needs no Minecraft type: the platform is reached through the small
 * {@link MainThread} port, which {@code UmcpPlugin} implements with the Bukkit scheduler. That keeps the rules
 * (never wait on yourself, never run work for a caller who gave up, fail everything at once on shutdown) testable.
 */
final class PaperGameThread implements GameThread {
    /** What the platform must offer. */
    interface MainThread {
        /** Is the calling thread the server's main thread? */
        boolean isMainThread();

        /** Queues the task for the main thread. May throw a RuntimeException if the platform no longer accepts tasks. */
        void execute(Runnable task);
    }

    private final MainThread main;
    private final Set<CompletableFuture<?>> waiting = ConcurrentHashMap.newKeySet();
    private volatile boolean accepting = true;

    PaperGameThread(MainThread main) {
        this.main = main;
    }

    /**
     * After this, every submit fails at once, and every task still waiting for the main thread fails now instead of
     * leaving its caller to run into a timeout. Tasks that are already queued with the platform will find their
     * future done and do nothing.
     */
    void shutdown() {
        accepting = false;
        IllegalStateException stopping = new IllegalStateException("the plugin is shutting down");
        for (CompletableFuture<?> future : waiting) {
            future.completeExceptionally(stopping);
        }
        waiting.clear();
    }

    @Override
    public <T> CompletableFuture<T> submit(Callable<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (!accepting) {
            future.completeExceptionally(new IllegalStateException("the plugin is shutting down"));
            return future;
        }
        Runnable run = () -> {
            if (future.isDone()) {
                return; // the caller gave up (timeout) or the plugin is stopping: do not touch the world for nobody
            }
            try {
                future.complete(task.call());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        if (main.isMainThread()) {
            run.run(); // never wait on ourselves
            return future;
        }
        waiting.add(future);
        future.whenComplete((result, error) -> waiting.remove(future));
        if (!accepting) { // shutdown() ran between the first check and the add: it may not have seen this future
            future.completeExceptionally(new IllegalStateException("the plugin is shutting down"));
            return future;
        }
        try {
            main.execute(run);
        } catch (RuntimeException e) { // e.g. the plugin was disabled between the check and the call
            future.completeExceptionally(e);
        }
        return future;
    }
}
