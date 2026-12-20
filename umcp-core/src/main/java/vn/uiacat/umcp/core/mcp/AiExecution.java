package vn.uiacat.umcp.core.mcp;

import java.util.concurrent.Callable;

/**
 * Marks "this code is running because an AI client asked for it". The Paper adapter wraps every command it
 * dispatches on behalf of a tool in {@link #run}; the {@code /umcp} command checks {@link #active()} and refuses,
 * so an AI can never approve its own confirmations or rotate credentials through a command it triggered.
 */
public final class AiExecution {
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private AiExecution() {
    }

    public static boolean active() {
        return Boolean.TRUE.equals(ACTIVE.get());
    }

    public static <T> T run(Callable<T> task) throws Exception {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(Boolean.TRUE);
        try {
            return task.call();
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }
}
