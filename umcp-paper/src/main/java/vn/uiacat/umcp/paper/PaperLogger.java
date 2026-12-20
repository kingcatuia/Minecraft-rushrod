package vn.uiacat.umcp.paper;

import java.util.logging.Level;
import java.util.logging.Logger;
import vn.uiacat.umcp.core.UmcpLogger;

/**
 * Sends the core's log lines to the plugin's {@link Logger}. {@code UmcpCore} already wraps whatever it is given in
 * a redacting logger, so token-shaped strings never get here; this class additionally flattens control characters so
 * a message built from outside text cannot forge extra console lines.
 */
final class PaperLogger implements UmcpLogger {
    private final Logger logger;
    private volatile boolean debug;

    PaperLogger(Logger logger) {
        this.logger = logger;
    }

    void debug(boolean enabled) {
        this.debug = enabled;
    }

    @Override
    public void info(String message) {
        logger.info(clean(message));
    }

    @Override
    public void warn(String message) {
        logger.warning(clean(message));
    }

    @Override
    public void error(String message, Throwable error) {
        if (error == null) {
            logger.severe(clean(message));
        } else {
            logger.log(Level.SEVERE, clean(message), error);
        }
    }

    @Override
    public void debug(String message) {
        if (debug) {
            logger.info("[debug] " + clean(message));
        }
    }

    /** Replaces line breaks and other control characters with a space. */
    static String clean(String message) {
        if (message == null) {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            if (Character.isISOControl(c)) {
                if (sb == null) {
                    sb = new StringBuilder(message.length());
                    sb.append(message, 0, i);
                }
                sb.append(' ');
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? message : sb.toString();
    }
}
