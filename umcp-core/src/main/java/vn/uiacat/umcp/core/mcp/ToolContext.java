package vn.uiacat.umcp.core.mcp;

import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.spi.GameThread;

/** Everything a tool may use while it runs. */
public final class ToolContext {
    private final GameThread gameThread;
    private final long timeoutMs;
    private final String clientIp;
    private final String sessionId;
    private final UmcpLogger log;

    public ToolContext(GameThread gameThread, long timeoutMs, String clientIp, String sessionId, UmcpLogger log) {
        this.gameThread = gameThread;
        this.timeoutMs = timeoutMs;
        this.clientIp = clientIp;
        this.sessionId = sessionId;
        this.log = log;
    }

    public String clientIp() {
        return clientIp;
    }

    public String sessionId() {
        return sessionId;
    }

    public long timeoutMs() {
        return timeoutMs;
    }

    public UmcpLogger log() {
        return log;
    }

    /**
     * Runs {@code task} on the game's main thread and waits for it, but never longer than the configured timeout, so
     * a lagging server cannot pile up blocked worker threads. The HTTP/worker thread blocks here, never the game loop.
     */
    public <T> T onGameThread(Callable<T> task) throws ToolException {
        CompletableFuture<T> future;
        try {
            future = gameThread.submit(task);
        } catch (RuntimeException e) {
            throw new ToolException("The Minecraft server is not accepting tasks right now.", e);
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new ToolException("Timed out after " + timeoutMs
                    + " ms waiting for the Minecraft main thread (the server may be lagging or shutting down).");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ToolException("The request was interrupted.");
        } catch (CancellationException e) {
            throw new ToolException("The operation was cancelled (the server may be stopping).");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof ToolException) {
                throw (ToolException) cause;
            }
            if (cause instanceof IllegalArgumentException && cause.getMessage() != null) {
                throw new ToolException(cause.getMessage());
            }
            log.error("A tool task failed on the main thread", cause);
            throw new ToolException("The operation failed on the server (see the server log for details).");
        }
    }
}
