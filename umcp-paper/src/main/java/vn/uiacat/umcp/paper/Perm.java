package vn.uiacat.umcp.paper;

/** Permission nodes. They are declared in plugin.yml; a unit test keeps the two lists identical. */
public final class Perm {
    public static final String ADMIN = "umcp.admin";
    public static final String CREDENTIALS = "umcp.admin.credentials";
    public static final String CONFIRM = "umcp.admin.confirm";
    public static final String CHAT_USE = "umcp.chat.use";
    public static final String CHAT_ADMIN = "umcp.chat.admin";
    /** Followed by a tool group id: what the AI may use for a player who asks it to. */
    public static final String CHAT_TOOLS_PREFIX = "umcp.chat.tools.";

    private Perm() {
    }
}
