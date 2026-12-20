package vn.uiacat.umcp.core;

import vn.uiacat.umcp.core.security.Redactor;

/** Minimal logging port. Adapters map it to the host platform's logger. Messages must never contain secrets. */
public interface UmcpLogger {
    void info(String message);

    void warn(String message);

    void error(String message, Throwable error);

    void debug(String message);

    /** Wraps a logger so every message is scrubbed of token-shaped strings before it is written. */
    static UmcpLogger redacting(UmcpLogger delegate) {
        return new UmcpLogger() {
            @Override
            public void info(String message) {
                delegate.info(Redactor.redact(message));
            }

            @Override
            public void warn(String message) {
                delegate.warn(Redactor.redact(message));
            }

            @Override
            public void error(String message, Throwable error) {
                delegate.error(Redactor.redact(message), error);
            }

            @Override
            public void debug(String message) {
                delegate.debug(Redactor.redact(message));
            }
        };
    }

    /** Writes to System.out / System.err. Used by tests and the stand-alone harness. */
    static UmcpLogger stdout() {
        return new UmcpLogger() {
            @Override
            public void info(String message) {
                System.out.println("[UMCP][INFO] " + message);
            }

            @Override
            public void warn(String message) {
                System.out.println("[UMCP][WARN] " + message);
            }

            @Override
            public void error(String message, Throwable error) {
                System.out.println("[UMCP][ERROR] " + message + (error == null ? "" : " :: " + error));
            }

            @Override
            public void debug(String message) {
                // quiet by default
            }
        };
    }

    /** Discards everything. */
    static UmcpLogger silent() {
        return new UmcpLogger() {
            @Override
            public void info(String message) {
            }

            @Override
            public void warn(String message) {
            }

            @Override
            public void error(String message, Throwable error) {
            }

            @Override
            public void debug(String message) {
            }
        };
    }
}
