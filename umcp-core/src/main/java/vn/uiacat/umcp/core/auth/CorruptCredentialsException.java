package vn.uiacat.umcp.core.auth;

import java.io.IOException;

/** The credentials file exists but its content is invalid. The file has already been moved aside. */
public final class CorruptCredentialsException extends IOException {
    private static final long serialVersionUID = 1L;

    public CorruptCredentialsException(String message, Throwable cause) {
        super(message, cause);
    }
}
