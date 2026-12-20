package vn.uiacat.umcp.paper;

/**
 * Every sentence the plugin says, in English and Vietnamese. A message is an enum constant, so a message that does
 * not exist cannot be used, and a constant cannot be added without both languages. Placeholders are {@code {0}},
 * {@code {1}}, ... and must be the same set in both texts (a unit test checks this). Pure Java, no Minecraft types.
 */
public enum Msg {
    // ---------------------------------------------------------------- general
    NO_PERMISSION("You do not have permission to use this command.",
            "Bạn không có quyền dùng lệnh này."),
    REFUSED_FROM_AI("This command cannot run from an action that an AI started.",
            "Lệnh này không thể chạy từ thao tác do AI khởi tạo."),
    UNKNOWN_SUBCOMMAND("Unknown sub-command: {0}. Type /umcp for help.",
            "Lệnh con không tồn tại: {0}. Gõ /umcp để xem trợ giúp."),
    BAD_ARGUMENT("Unknown argument: {0}. Type /umcp for help.",
            "Tham số không hợp lệ: {0}. Gõ /umcp để xem trợ giúp."),
    SERVICE_NOT_RUNNING("The MCP service is not running. Fix config.yml, then run /umcp restart.",
            "Dịch vụ MCP đang không chạy. Hãy sửa config.yml rồi chạy /umcp restart."),
    INTERNAL_ERROR("Something went wrong. See the server log.",
            "Có lỗi xảy ra. Hãy xem log của server."),
    WORD_ON("on", "bật"),
    WORD_OFF("off", "tắt"),
    WORD_YES("yes", "có"),
    WORD_NO("no", "không"),
    WORD_NONE("none", "không có"),
    WORD_KEY_SET("set", "đã có"),
    WORD_KEY_MISSING("missing", "thiếu"),

    // ---------------------------------------------------------------- help
    HELP_TITLE("Universal Minecraft MCP Connector - by King Cat Uia",
            "Universal Minecraft MCP Connector - tác giả King Cat Uia"),
    HELP_NONE("You have no UMCP permissions.", "Bạn không có quyền UMCP nào."),
    HELP_STATUS("/umcp status - service state, address and counters",
            "/umcp status - trạng thái dịch vụ, địa chỉ và số liệu"),
    HELP_CREDENTIALS("/umcp credentials - the connection address (a new token is shown only once)",
            "/umcp credentials - địa chỉ kết nối (token mới chỉ hiện một lần)"),
    HELP_REGENERATE("/umcp regenerate [token|endpoint|all] - new credentials; the old ones stop working at once",
            "/umcp regenerate [token|endpoint|all] - tạo thông tin mới; thông tin cũ vô hiệu ngay lập tức"),
    HELP_REVOKE("/umcp revoke [token|endpoint|all] - switch credentials off without creating new ones",
            "/umcp revoke [token|endpoint|all] - thu hồi, không tạo thông tin mới"),
    HELP_RESTART("/umcp restart - re-read config.yml and restart the MCP service",
            "/umcp restart - đọc lại config.yml và khởi động lại dịch vụ MCP"),
    HELP_TOOLS("/umcp tools - tool groups and tools", "/umcp tools - các nhóm tool và tool"),
    HELP_TEST("/umcp test - run the connection self-test", "/umcp test - chạy kiểm tra kết nối tự động"),
    HELP_SESSIONS("/umcp sessions - connected MCP clients", "/umcp sessions - các MCP client đang kết nối"),
    HELP_EXPORT("/umcp export - write the new connection details to a private file",
            "/umcp export - ghi thông tin kết nối mới ra một file riêng tư"),
    HELP_APPROVALS("/umcp pending | confirm <id> | deny <id> - approvals asked for by external MCP clients",
            "/umcp pending | confirm <id> | deny <id> - phê duyệt yêu cầu của MCP client bên ngoài"),
    HELP_CHAT("/umcp chat [status|on|off|clear|provider] - in-game AI chat (write {0} <message> in chat)",
            "/umcp chat [status|on|off|clear|provider] - AI chat trong game (gõ {0} <câu hỏi> vào chat)"),

    // ---------------------------------------------------------------- status
    STATUS_TITLE("UMCP status: {0}", "Trạng thái UMCP: {0}"),
    STATUS_LISTEN("Listening on {0} (TLS: {1})", "Đang lắng nghe tại {0} (TLS: {1})"),
    STATUS_URL("Endpoint URL (masked): {0}", "Endpoint URL (đã che): {0}"),
    STATUS_AUTH("Auth mode: {0} | endpoint: {1} | generation: {2}",
            "Chế độ xác thực: {0} | endpoint: {1} | thế hệ: {2}"),
    STATUS_TOKEN_ACTIVE("Token: active (hint {0}), created {1}", "Token: đang hoạt động (gợi ý {0}), tạo lúc {1}"),
    STATUS_TOKEN_NONE("Token: none (revoked)", "Token: không có (đã thu hồi)"),
    STATUS_ENDPOINT_ACTIVE("Endpoint: active, created {0}", "Endpoint: đang hoạt động, tạo lúc {0}"),
    STATUS_ENDPOINT_NONE("Endpoint: none (revoked)", "Endpoint: không có (đã thu hồi)"),
    STATUS_COUNTS("Sessions: {0} | streams: {1} | pending approvals: {2} | tools: {3} registered, {4} visible",
            "Phiên: {0} | luồng SSE: {1} | chờ phê duyệt: {2} | tool: {3} đã đăng ký, {4} đang hiện"),
    STATUS_TRAFFIC("Requests: {0} | auth failures: {1} | lockouts: {2} | rate limited: {3} | tool calls: {4} | "
            + "tool errors: {5} | sessions cut: {6}",
            "Request: {0} | xác thực sai: {1} | bị khóa IP: {2} | bị giới hạn tốc độ: {3} | lượt gọi tool: {4} | "
                    + "tool lỗi: {5} | phiên bị ngắt: {6}"),
    STATUS_CHAT("AI chat: {0} | provider: {1} ({2}) | API key: {3} | running: {4} | conversations: {5}",
            "AI chat: {0} | provider: {1} ({2}) | API key: {3} | đang chạy: {4} | hội thoại: {5}"),
    STATUS_CHAT_PROBLEM("AI chat is not ready: {0}", "AI chat chưa sẵn sàng: {0}"),

    // ---------------------------------------------------------------- credentials
    CRED_ENDPOINT("Endpoint URL: {0}", "Endpoint URL: {0}"),
    CRED_ENDPOINT_MASKED("Endpoint URL (masked in the console): {0}", "Endpoint URL (đã che trong console): {0}"),
    CRED_TOKEN_NEW("Access token (shown only once): {0}", "Access token (chỉ hiện một lần): {0}"),
    CRED_TOKEN_HIDDEN("Access token: cannot be shown again, only a hash is stored (hint {0}). Run /umcp regenerate "
            + "token for a new one.",
            "Access token: không thể xem lại, server chỉ lưu bản băm (gợi ý {0}). Chạy /umcp regenerate token để "
                    + "tạo token mới."),
    CRED_TOKEN_NONE("Access token: none (revoked). Run /umcp regenerate token.",
            "Access token: không có (đã thu hồi). Chạy /umcp regenerate token."),
    CRED_ENDPOINT_NONE("Endpoint: none (revoked). Run /umcp regenerate endpoint.",
            "Endpoint: không có (đã thu hồi). Chạy /umcp regenerate endpoint."),
    CRED_COPY_HINT("Click a value to copy it. Never share it.", "Bấm vào giá trị để sao chép. Đừng chia sẻ cho ai."),
    CRED_HOW_BEARER("Clients send the token as: Authorization: Bearer <token>.",
            "Client gửi token dưới dạng: Authorization: Bearer <token>."),
    CRED_HOW_ENDPOINT_SECRET("In this mode the secret address alone is the credential; keep the URL private.",
            "Ở chế độ này chỉ cần địa chỉ bí mật; hãy giữ kín URL."),
    CRED_HOW_BOTH("Clients need both the secret address and the token (Authorization: Bearer <token>).",
            "Client cần cả địa chỉ bí mật lẫn token (Authorization: Bearer <token>)."),
    CRED_CONSOLE_HINT("The console never prints secrets. Run /umcp credentials in game as an OP, or /umcp export.",
            "Console không bao giờ in thông tin bí mật. Hãy chạy /umcp credentials trong game bằng tài khoản OP, "
                    + "hoặc /umcp export."),

    // ---------------------------------------------------------------- regenerate / revoke
    SCOPE_TOKEN("the access token", "access token"),
    SCOPE_ENDPOINT("the endpoint", "endpoint"),
    SCOPE_ALL("the access token and the endpoint", "access token và endpoint"),
    ROTATE_CONFIRM("This invalidates {0} at once and disconnects every AI client that uses it. Run {1} to continue.",
            "Thao tác này vô hiệu hóa {0} ngay lập tức và ngắt mọi AI client đang dùng nó. Chạy {1} để tiếp tục."),
    REGENERATE_DONE("New credentials created for {0}. The old ones no longer work; {1} session(s) were cut. "
            + "Reconnect your AI clients with the new details.",
            "Đã tạo thông tin mới cho {0}. Thông tin cũ không còn dùng được; đã ngắt {1} phiên. "
                    + "Hãy kết nối lại AI client bằng thông tin mới."),
    REVOKE_DONE("Revoked {0}. Nothing can connect with it any more; {1} session(s) were cut.",
            "Đã thu hồi {0}. Không còn gì kết nối được bằng nó; đã ngắt {1} phiên."),
    ROTATE_ENDPOINT_FIXED("The endpoint is fixed (auth.endpoint-mode: fixed), so only the token can be regenerated.",
            "Endpoint đang ở chế độ cố định (auth.endpoint-mode: fixed) nên chỉ tạo lại được token."),
    ROTATE_NOTHING("Nothing to revoke: that credential is not active.",
            "Không có gì để thu hồi: thông tin đó hiện không hoạt động."),
    ROTATE_PERSIST_FAILED("The new credentials could not be saved, so the old ones stay valid. See the server log.",
            "Không lưu được thông tin mới nên thông tin cũ vẫn còn hiệu lực. Xem log của server."),

    // ---------------------------------------------------------------- restart
    RESTART_RUNNING("Restarting the MCP service...", "Đang khởi động lại dịch vụ MCP..."),
    RESTART_BAD_CONFIG("config.yml has problems, so nothing was changed: {0}",
            "config.yml có lỗi nên chưa thay đổi gì: {0}"),
    RESTART_DONE("The MCP service restarted. Listening on {0}.", "Đã khởi động lại dịch vụ MCP. Đang lắng nghe tại {0}."),
    RESTART_FAILED("The MCP service could not start: {0}", "Dịch vụ MCP không khởi động được: {0}"),
    CONFIG_WARNING("Warning: {0}", "Cảnh báo: {0}"),

    // ---------------------------------------------------------------- tools
    TOOLS_HEADER("Tool groups ({0} tools registered):", "Các nhóm tool ({0} tool đã đăng ký):"),
    TOOLS_GROUP("{0}: {1} | approval for external MCP clients: {2}",
            "{0}: {1} | cần phê duyệt với MCP client bên ngoài: {2}"),
    TOOLS_NAMES("  {0}", "  {0}"),
    TOOLS_CHAT_NOTE("AI chat also needs the group in chat.allowed-groups and the player's umcp.chat.tools.<group> "
            + "permission; the console group is never available to it.",
            "AI chat còn cần nhóm nằm trong chat.allowed-groups và quyền umcp.chat.tools.<nhóm> của người chơi; "
                    + "nhóm console không bao giờ dùng được từ AI chat."),

    // ---------------------------------------------------------------- self-test
    TEST_RUNNING("Running the self-test...", "Đang chạy kiểm tra tự động..."),
    TEST_LINE("{0} {1}: {2}", "{0} {1}: {2}"),
    TEST_SUMMARY("Self-test finished: {0} passed, {1} warnings, {2} failed.",
            "Kiểm tra xong: {0} đạt, {1} cảnh báo, {2} lỗi."),

    // ---------------------------------------------------------------- approvals (external MCP clients)
    PENDING_NONE("No approvals are waiting.", "Không có yêu cầu nào đang chờ phê duyệt."),
    PENDING_HEADER("Waiting for approval (asked for by external MCP clients):",
            "Đang chờ phê duyệt (do MCP client bên ngoài yêu cầu):"),
    PENDING_ITEM("{0} | tool {1} | from {2} | {3} | expires in {4}s",
            "{0} | tool {1} | từ {2} | {3} | hết hạn sau {4} giây"),
    CONFIRM_USAGE("Usage: /umcp confirm <id>", "Cách dùng: /umcp confirm <id>"),
    DENY_USAGE("Usage: /umcp deny <id>", "Cách dùng: /umcp deny <id>"),
    CONFIRM_OK("Approved {0}. The AI client must repeat its call with confirmation_id {0}.",
            "Đã phê duyệt {0}. AI client phải gọi lại với confirmation_id {0}."),
    DENY_OK("Denied {0}.", "Đã từ chối {0}."),
    APPROVAL_UNKNOWN("No waiting approval {0} (unknown, already decided or expired).",
            "Không có yêu cầu {0} đang chờ (không tồn tại, đã xử lý hoặc đã hết hạn)."),
    NOTIFY_TITLE("An external AI client asks for approval:", "Một AI client bên ngoài xin phê duyệt:"),
    NOTIFY_BODY("Tool {0} | from {1} | {2}", "Tool {0} | từ {1} | {2}"),
    NOTIFY_EXPIRES("Approval {0} expires in {1} seconds.", "Yêu cầu {0} hết hạn sau {1} giây."),
    NOTIFY_APPROVE("[Approve]", "[Duyệt]"),
    NOTIFY_DENY("[Deny]", "[Từ chối]"),
    NOTIFY_HOVER("Puts {0} in your chat box; press Enter to send it.",
            "Điền sẵn {0} vào khung chat; nhấn Enter để gửi."),
    ALERT("Security alert: {0}", "Cảnh báo bảo mật: {0}"),

    // ---------------------------------------------------------------- sessions / export
    SESSIONS_NONE("No MCP client is connected.", "Chưa có MCP client nào kết nối."),
    SESSIONS_HEADER("Connected MCP clients ({0}):", "Các MCP client đang kết nối ({0}):"),
    SESSIONS_ITEM("{0} | {1} | {2} | age {3} | idle {4} | stream: {5}",
            "{0} | {1} | {2} | tuổi {3} | rảnh {4} | luồng SSE: {5}"),
    EXPORT_DONE("Wrote {0}. It holds the secrets: read it now; it deletes itself in {1} seconds. Keep it private.",
            "Đã ghi {0}. File chứa thông tin bí mật: hãy đọc ngay; nó tự xóa sau {1} giây. Giữ kín file này."),
    EXPORT_FAILED("{0}", "{0}"),

    // ---------------------------------------------------------------- /umcp chat (administration and own status)
    CHAT_USAGE("Usage: /umcp chat [status|on|off|clear [player|all]|provider [id]]",
            "Cách dùng: /umcp chat [status|on|off|clear [người chơi|all]|provider [id]]"),
    CHAT_PLAYER_STATUS("AI chat is {0}. Write {1} <message> in chat. Your conversation has {2} exchange(s); "
            + "/umcp chat clear starts a new one.",
            "AI chat đang {0}. Gõ {1} <câu hỏi> vào chat. Hội thoại của bạn có {2} lượt; /umcp chat clear để "
                    + "bắt đầu lại."),
    CHAT_ON_DONE("AI chat is now on (saved in config.yml).", "Đã bật AI chat (đã lưu vào config.yml)."),
    CHAT_OFF_DONE("AI chat is now off (saved in config.yml).", "Đã tắt AI chat (đã lưu vào config.yml)."),
    CHAT_SAVE_FAILED("Changed for now, but config.yml could not be saved ({0}); the change is lost at the next "
            + "restart.",
            "Đã đổi tạm thời, nhưng không lưu được config.yml ({0}); thay đổi sẽ mất khi khởi động lại."),
    CHAT_PROVIDER_CURRENT("Active provider: {0}. Available: {1}.", "Provider đang dùng: {0}. Có sẵn: {1}."),
    CHAT_PROVIDER_SET("Provider switched to {0} (saved in config.yml).",
            "Đã chuyển sang provider {0} (đã lưu vào config.yml)."),
    CHAT_PROVIDER_UNKNOWN("{0}", "{0}"),
    CHAT_CLEARED_OWN("Your AI conversation was cleared.", "Đã xóa hội thoại AI của bạn."),
    CHAT_CLEARED_NONE("You had no AI conversation to clear.", "Bạn chưa có hội thoại AI nào để xóa."),
    CHAT_CLEARED_PLAYER("Cleared the AI conversation of {0}.", "Đã xóa hội thoại AI của {0}."),
    CHAT_CLEARED_ALL("Cleared {0} AI conversation(s).", "Đã xóa {0} hội thoại AI."),
    CHAT_NO_SUCH_PLAYER("No online player is named {0}.", "Không có người chơi online tên {0}."),
    CHAT_PROBE_RUNNING("Checking the connection to provider {0}...", "Đang kiểm tra kết nối tới provider {0}..."),
    CHAT_PROBE_OK("Connection OK: {0}", "Kết nối ổn: {0}"),
    CHAT_PROBE_FAIL("Connection check failed: {0}", "Kiểm tra kết nối thất bại: {0}"),

    // ---------------------------------------------------------------- AI chat, what a player sees
    CHAT_WORKING("The AI is working on it...", "AI đang xử lý..."),
    CHAT_THINKING("The AI is thinking...", "AI đang suy nghĩ..."),
    CHAT_RUNNING_TOOL("The AI is running {0}...", "AI đang chạy tool {0}..."),
    CHAT_TOOLS_USED("Tools used: {0}", "Tool đã dùng: {0}"),
    CHAT_TRUNCATED("(answer shortened)", "(câu trả lời đã được rút gọn)"),
    CHAT_STEP_LIMITED("(the AI was stopped before it finished)", "(AI bị dừng trước khi làm xong)"),
    CHAT_NO_PERMISSION("You may not talk to the AI (permission umcp.chat.use).",
            "Bạn không được phép dùng AI (quyền umcp.chat.use)."),
    CHAT_NOT_READY("AI chat is not set up yet. Ask an admin.", "AI chat chưa được cài đặt. Hãy hỏi admin."),
    CHAT_NOT_READY_ADMIN("AI chat is not set up: {0}", "AI chat chưa được cài đặt: {0}"),
    CHAT_SERVICE_DOWN("AI chat is unavailable while the MCP service is not running. Ask an admin.",
            "AI chat không dùng được khi dịch vụ MCP không chạy. Hãy hỏi admin."),
    CHAT_EMPTY("Write something after {0}, for example: {0} what time is it?",
            "Hãy viết nội dung sau {0}, ví dụ: {0} mấy giờ rồi?"),
    CHAT_TOO_LONG("That message is too long (at most {0} characters).",
            "Tin nhắn quá dài (tối đa {0} ký tự)."),
    CHAT_ALREADY_RUNNING("Wait for the previous answer first.", "Hãy đợi câu trả lời trước đã."),
    CHAT_COOLDOWN("Please wait {0} s before asking again.", "Vui lòng đợi {0} giây rồi hỏi tiếp."),
    CHAT_RATE_LIMITED("You are asking too fast. Try again in {0} s.", "Bạn hỏi quá nhanh. Thử lại sau {0} giây."),
    CHAT_BUSY("The AI is busy right now. Try again in a moment.", "AI đang bận. Hãy thử lại sau ít phút."),
    CHAT_DISABLED("AI chat is off.", "AI chat đang tắt."),
    FAIL_PROVIDER_AUTH("The AI service rejected the server's API key. Tell an admin.",
            "Dịch vụ AI từ chối API key của server. Hãy báo admin."),
    FAIL_PROVIDER_RATE_LIMIT("The AI service is limiting requests. Try again later.",
            "Dịch vụ AI đang giới hạn lượt gọi. Hãy thử lại sau."),
    FAIL_PROVIDER_TIMEOUT("The AI service took too long to answer.", "Dịch vụ AI trả lời quá lâu."),
    FAIL_PROVIDER_NETWORK("The AI service cannot be reached right now.", "Hiện không kết nối được tới dịch vụ AI."),
    FAIL_PROVIDER_ERROR("The AI service returned an error.", "Dịch vụ AI trả về lỗi."),
    FAIL_PROVIDER_BLOCKED("The AI service refused to answer that.", "Dịch vụ AI từ chối trả lời nội dung này."),
    FAIL_PROVIDER_CONFIG("AI chat is misconfigured. Tell an admin.", "AI chat bị cấu hình sai. Hãy báo admin."),
    FAIL_TOTAL_TIMEOUT("The request took too long and was cancelled.", "Yêu cầu quá lâu nên đã bị hủy."),
    FAIL_STEP_LIMIT("The AI needed too many steps and was stopped.", "AI cần quá nhiều bước nên đã bị dừng."),
    FAIL_EMPTY_ANSWER("The AI gave an empty answer.", "AI trả lời rỗng."),
    FAIL_INTERNAL("Something went wrong. See the server log.", "Có lỗi xảy ra. Hãy xem log của server."),
    FAIL_DETAIL("{0} ({1})", "{0} ({1})"),

    // ---------------------------------------------------------------- console log lines
    LOG_STARTED("MCP service is listening on {0}", "Dịch vụ MCP đang lắng nghe tại {0}"),
    LOG_FIRST_RUN("First start: new credentials were created. The console never prints secrets: run /umcp "
            + "credentials in game as an OP, or /umcp export.",
            "Lần chạy đầu tiên: đã tạo thông tin xác thực mới. Console không in thông tin bí mật: hãy chạy /umcp "
                    + "credentials trong game bằng tài khoản OP, hoặc /umcp export."),
    LOG_START_FAILED("The MCP service did not start: {0}", "Dịch vụ MCP không khởi động được: {0}"),
    LOG_CONFIG_PROBLEM("config.yml: {0}", "config.yml: {0}"),
    LOG_CONFIG_UNREADABLE("config.yml cannot be read ({0}). The plugin stays off until it is fixed.",
            "Không đọc được config.yml ({0}). Plugin giữ trạng thái tắt cho đến khi bạn sửa."),
    LOG_CHAT_STATE("AI chat is {0}; provider: {1}", "AI chat đang {0}; provider: {1}"),
    LOG_CHAT_FAILURE("AI chat request of {0} failed: {1}", "Yêu cầu AI chat của {0} thất bại: {1}"),
    LOG_APPROVAL("Approval {0} requested by an external MCP client: tool {1}, from {2}",
            "MCP client bên ngoài xin phê duyệt {0}: tool {1}, từ {2}"),
    LOG_STOPPED("MCP service stopped.", "Đã dừng dịch vụ MCP."),
    LOG_NO_COMMAND("The /umcp command is missing from plugin.yml; the plugin cannot be controlled in game.",
            "Thiếu lệnh /umcp trong plugin.yml; không thể điều khiển plugin trong game."),
    LOG_ENABLE_FAILED("The plugin could not start ({0}). Details follow.",
            "Plugin không khởi động được ({0}). Chi tiết ở bên dưới."),
    LOG_INCOMPATIBLE("This server looks incompatible with the plugin: {0} is missing. The plugin is built against the "
            + "Paper 1.21.11 API; see the README for the versions that were tested.",
            "Server này có vẻ không tương thích với plugin: thiếu {0}. Plugin được build theo API Paper 1.21.11; "
                    + "xem README để biết các phiên bản đã được kiểm thử."),
    YAML_AT_LINE("invalid YAML near line {0}, column {1}", "YAML sai cú pháp gần dòng {0}, cột {1}"),
    YAML_UNREADABLE("the file cannot be read or is not valid YAML ({0})",
            "không đọc được file hoặc file không phải YAML hợp lệ ({0})");

    private final String en;
    private final String vi;

    Msg(String en, String vi) {
        this.en = en;
        this.vi = vi;
    }

    /** The text of this message in the given language ({@code en}, otherwise Vietnamese) with its placeholders filled. */
    public String text(String language, Object... args) {
        return fill("en".equalsIgnoreCase(language) ? en : vi, args);
    }

    String template(String language) {
        return "en".equalsIgnoreCase(language) ? en : vi;
    }

    /** Replaces {@code {n}} by the n-th argument; a placeholder without an argument stays as it is. */
    static String fill(String template, Object... args) {
        if (args == null || args.length == 0 || template.indexOf('{') < 0) {
            return template;
        }
        StringBuilder out = new StringBuilder(template.length() + 16);
        int i = 0;
        while (i < template.length()) {
            char c = template.charAt(i);
            if (c == '{') {
                int close = template.indexOf('}', i);
                if (close > i + 1 && close - i <= 3 && allDigits(template, i + 1, close)) {
                    int index = Integer.parseInt(template.substring(i + 1, close));
                    if (index < args.length) {
                        out.append(args[index]);
                        i = close + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean allDigits(String s, int from, int to) {
        for (int k = from; k < to; k++) {
            if (s.charAt(k) < '0' || s.charAt(k) > '9') {
                return false;
            }
        }
        return true;
    }
}
