package vn.uiacat.umcp.core.auth;

/**
 * Outcome of authenticating one request.
 *
 * @param result            what to answer
 * @param generation        the credential generation the request was checked against
 * @param invalidCredential true if a credential was presented and was wrong (counts toward the IP lockout);
 *                          a request that simply carries no credential is not a guess
 */
public record AuthDecision(Result result, long generation, boolean invalidCredential) {
    public enum Result {
        OK,
        /** No such endpoint (wrong or revoked URL): answer 404 and reveal nothing. */
        NOT_FOUND,
        /** Missing or wrong token: answer 401. */
        UNAUTHORIZED,
        /** Server-side configuration prevents authentication (for example endpoint-secret with a fixed endpoint). */
        UNAVAILABLE
    }

    public boolean ok() {
        return result == Result.OK;
    }
}
