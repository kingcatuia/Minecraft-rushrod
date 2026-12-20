package vn.uiacat.umcp.core.chat.provider;

import java.util.List;

/** One answer of the model: text, tool calls, or both. */
public record AiStep(String text, List<AiToolCall> toolCalls, Finish finish) {
    public enum Finish {
        /** The model is done. */
        END,
        /** The model wants tool results before it continues. */
        TOOL_CALLS,
        /** Cut off by the output token limit. */
        LENGTH,
        /** Refused or blocked by the provider's safety system. */
        BLOCKED,
        OTHER
    }

    public AiStep {
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public boolean wantsTools() {
        return !toolCalls.isEmpty();
    }
}
