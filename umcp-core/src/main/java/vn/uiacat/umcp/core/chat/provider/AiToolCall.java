package vn.uiacat.umcp.core.chat.provider;

import java.util.Map;

/**
 * A tool call requested by the model. {@code id} may be {@code null} for providers that do not issue ids.
 * {@code argumentsError} is set when the model's arguments were not a JSON object; {@code arguments} is then empty.
 */
public record AiToolCall(String id, String name, Map<String, Object> arguments, String argumentsError) {
    public AiToolCall(String id, String name, Map<String, Object> arguments) {
        this(id, name, arguments, null);
    }
}
