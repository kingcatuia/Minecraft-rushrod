package vn.uiacat.umcp.core.spi;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * Port to the host game's main thread. Network code never touches game state directly: it submits a task here
 * and waits (with a timeout) on a worker thread, so the game loop is never blocked by network I/O.
 */
public interface GameThread {
    /**
     * Schedules {@code task} on the game's main thread. The returned future completes with the task's result
     * (or its exception). Implementations must skip tasks whose future was cancelled before they started.
     */
    <T> CompletableFuture<T> submit(Callable<T> task);
}
