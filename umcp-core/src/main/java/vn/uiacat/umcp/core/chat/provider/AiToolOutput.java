package vn.uiacat.umcp.core.chat.provider;

/** What running a tool call produced, to be handed back to the model. {@code text} is untrusted data for it. */
public record AiToolOutput(String callId, String name, String text, boolean error) {
}
