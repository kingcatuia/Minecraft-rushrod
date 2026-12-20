package vn.uiacat.umcp.core.chat;

/**
 * Where a chat request reports to. The Paper adapter implements it to talk to one player. Methods are called from
 * worker threads and must not block for long; they must also be safe to call after the player left.
 */
public interface ChatSink {
    enum Phase {
        /** Waiting for the AI provider. */
        THINKING,
        /** Running a tool; the detail is the tool name. */
        TOOL
    }

    void progress(Phase phase, String detail);

    /**
     * The answer, already stripped of markdown, scrubbed of secrets and wrapped. {@code stepLimited} is true when
     * the model was stopped before it finished.
     */
    void reply(ChatFormatter.Formatted reply, boolean stepLimited);

    void failure(ChatFailure kind, String detail);

    /** False once the player left; the request is then cancelled and nothing more is delivered. */
    boolean online();
}
