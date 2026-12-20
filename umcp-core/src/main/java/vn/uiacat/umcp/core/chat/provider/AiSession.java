package vn.uiacat.umcp.core.chat.provider;

import java.util.List;

/**
 * The provider-specific state of ONE player request: the messages exchanged so far, in the provider's own format
 * (including whatever the provider needs echoed back, such as Anthropic content blocks or Gemini thought
 * signatures). Not thread-safe; one worker thread drives it. Not kept after the request ends.
 */
public interface AiSession {
    /** Sends the player's message (after the history given at open) and returns the model's first step. */
    AiStep start(String userMessage) throws AiProviderException;

    /** Hands back the results of the tool calls of the previous step and returns the model's next step. */
    AiStep submit(List<AiToolOutput> outputs) throws AiProviderException;
}
