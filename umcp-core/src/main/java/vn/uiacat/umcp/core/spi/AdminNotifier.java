package vn.uiacat.umcp.core.spi;

/** Port used to reach administrators (in-game chat, console, Discord bridge, ...). Called from worker threads. */
public interface AdminNotifier {
    /** An AI client asked for a high-impact action that needs a human decision. Never contains secrets. */
    void confirmationRequested(String id, String tool, String argumentsPreview, String origin, long expiresInSeconds);

    /** A security-relevant event such as an IP lockout. Never contains secrets. */
    void securityAlert(String message);

    static AdminNotifier none() {
        return new AdminNotifier() {
            @Override
            public void confirmationRequested(String id, String tool, String argumentsPreview, String origin,
                                              long expiresInSeconds) {
            }

            @Override
            public void securityAlert(String message) {
            }
        };
    }
}
