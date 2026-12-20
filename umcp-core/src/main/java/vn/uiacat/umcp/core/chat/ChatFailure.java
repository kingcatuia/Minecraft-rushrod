package vn.uiacat.umcp.core.chat;

/** Why a chat request that was accepted did not produce an answer. The detail text is safe to show. */
public enum ChatFailure {
    /** The provider rejected our API key. */
    PROVIDER_AUTH,
    PROVIDER_RATE_LIMIT,
    PROVIDER_TIMEOUT,
    PROVIDER_NETWORK,
    /** The provider failed or refused the request, or answered in an unexpected shape. */
    PROVIDER_ERROR,
    /** The provider's safety system blocked the request or the answer. */
    PROVIDER_BLOCKED,
    PROVIDER_CONFIG,
    /** The whole request took longer than {@code chat.limits.total-timeout-seconds}. */
    TOTAL_TIMEOUT,
    /** The model kept asking for tools and no answer came before {@code chat.limits.max-steps}. */
    STEP_LIMIT,
    EMPTY_ANSWER,
    /** A bug or an unexpected exception; details are in the server log. */
    INTERNAL
}
