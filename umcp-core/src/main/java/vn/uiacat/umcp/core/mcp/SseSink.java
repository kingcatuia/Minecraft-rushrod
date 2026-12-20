package vn.uiacat.umcp.core.mcp;

/** The server-to-client half of a legacy HTTP+SSE connection. Implemented by the transport. */
public interface SseSink {
    /** Sends one event. @return false if the client is gone (the sink is then closed). */
    boolean send(String event, String data);

    void close();

    boolean isOpen();
}
