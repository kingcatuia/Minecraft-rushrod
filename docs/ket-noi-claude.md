# Kết nối Claude

> **Chưa kiểm chứng với nền tảng thật.** Hướng dẫn này dựa trên tài liệu chính thức của Anthropic (đọc ngày 17-18/12/2026, ghi ở mục Nguồn) và trên việc plugin đã kết nối thành công với **SDK MCP chính thức** (Python và TypeScript) trong môi trường thử. Chưa có lần nào Claude (claude.ai, Claude Desktop, Claude Code) được kết nối tới plugin chạy trên server Paper thật. Giao diện và quy định của Claude có thể đã đổi: hãy đối chiếu với trang chính thức. Plugin **không** tuyên bố tương thích với Claude cho đến khi bạn (hoặc ai đó) thử thật và báo lại.

Có hai đường:

| Đường | Chạy ở đâu | Cần HTTPS công khai cổng 443? |
|---|---|---|
| **A. Connector tùy chỉnh trên Claude** (claude.ai, Claude Desktop, ứng dụng Claude) | Từ đám mây của Anthropic tới server của bạn | **Có** |
| **B. Claude Code** (CLI) | Từ máy của bạn tới server | Không, nếu máy của bạn tới được URL (cùng máy, mạng nội bộ hoặc đường hầm SSH) |

## A. Connector tùy chỉnh trên Claude

### Điều kiện (theo tài liệu của Anthropic)

- Gói: tài liệu liệt kê Free, Pro, Max, Ultra, Team, Enterprise; gói **Free chỉ được một** connector tùy chỉnh. Với Team/Enterprise, chỉ Owner (hoặc một số vai trò tùy chỉnh) mới thêm được; thành viên chỉ bấm "Connect".
- URL phải là **HTTPS ở cổng chuẩn 443**. Tài liệu ghi Claude không kết nối được tới URL chỉ định cổng khác.
- Kết nối đi **từ đám mây của Anthropic**, không phải từ máy của bạn, nên server phải truy cập được từ internet (hoặc chặn theo dải IP của Anthropic được công bố, hoặc dùng đường hầm MCP dành cho Enterprise). Địa chỉ mặc định `127.0.0.1:8765` của plugin vì vậy **không dùng trực tiếp được**: cần reverse proxy hoặc tunnel HTTPS, xem [https-reverse-proxy.md](https-reverse-proxy.md).
- Các kiểu đăng nhập Claude liệt kê: OAuth, **API key**, hoặc không đăng nhập. Plugin này **không** hỗ trợ OAuth; dùng "API key".

### Phía plugin

1. Đặt reverse proxy/tunnel HTTPS (cổng 443) trỏ về `127.0.0.1:8765`.
2. Trong `config.yml`:

   ```yaml
   server:
     host: "127.0.0.1"
     public-url: "https://mc.example.com"   # địa chỉ công khai, KHÔNG kèm /mcp
     trusted-proxies: ["127.0.0.1", "::1"]   # proxy chạy cùng máy
   auth:
     mode: "bearer"                          # mặc định
   ```

3. `/umcp restart`, rồi `/umcp test` (xem mục `http-probe` và `client-address`).
4. Trong game, bằng tài khoản OP: `/umcp credentials`. Lấy **Endpoint URL** (dạng `https://mc.example.com/mcp/<mã>`) và **Access Token** (`umcp_...`). Token chỉ hiện một lần.
5. Mặc định chỉ nhóm `read` được bật. Bật thêm nhóm khác chỉ khi bạn cần (xem lưu ý bên dưới).

### Phía Claude (các bước theo tài liệu cho gói Pro/Max)

1. Mở trang Connectors của Claude (`claude.ai/customize/connectors`) → **+ Add** → **Add custom connector**.
2. Dán Endpoint URL → **Continue** → kiểm tra tên.
3. **Sign-in method** → chọn **API key** → dán token `umcp_...` → ô **Send as** chọn **Authorization: Bearer** (Claude tự thêm chữ `Bearer`, nên chỉ dán token, đừng gõ "Bearer ").
4. **Add**.
5. Trong cuộc trò chuyện, bật connector ở menu "Search and tools" rồi thử: "Liệt kê người chơi đang online".

Tài liệu của Anthropic nói khóa API được lưu mã hóa; trên Team/Enterprise mọi người dùng connector dùng chung một khóa.

Với Team/Enterprise: Owner vào **Organization settings → Connectors → Add → Custom → Web**, làm các bước tương tự.

### Kiểm tra từ phía server

- `/umcp sessions` có một phiên mới (tên và phiên bản client do chính client tự khai, kèm địa chỉ IP).
- `audit.log` có `session.created` và `tool.call`.
- Nếu Claude báo lỗi kết nối: xem bảng xử lý sự cố trong [cai-dat.md](cai-dat.md) (401, 404, 429...).

### Lưu ý an toàn

- Tài liệu Anthropic cảnh báo chỉ bấm "Allow always" với server và tool bạn tin tưởng, và trong chế độ Research, Claude có thể gọi tool của connector **không cần phê duyệt thêm**; khuyên tắt các tool có khả năng ghi. Vì vậy hãy giữ nhóm `read` là nhóm duy nhất bật, trừ khi bạn thực sự cần AI sửa đổi server.
- Với các nhóm khác (`chat`, `player`, `world`, `admin`, `console`), plugin còn một lớp riêng: mặc định `require-confirmation: true`, tức lời gọi đầu tiên chưa chạy mà trả về mã; admin phải `/umcp confirm <mã>` trong game. Lớp này áp dụng cho Claude và mọi client MCP bên ngoài (không áp dụng cho AI Chat trong game).
- Sau `/umcp regenerate`, vào Connectors sửa connector (URL và khóa mới) hoặc xóa rồi thêm lại. Xem [regenerate.md](regenerate.md).
- Chặn theo IP: có thể giới hạn ở proxy chỉ cho dải IP của Anthropic (danh sách trong tài liệu IP của Anthropic). Không thay thế được token.

### Chưa biết / chưa thử

- Claude có kết nối được với cổng này hay không (chưa thử).
- Cách Claude phản ứng khi nhận `401` kèm `WWW-Authenticate: Bearer realm="umcp"` mà không có siêu dữ liệu OAuth (plugin không có OAuth).
- Plugin trả lời `POST` của Streamable HTTP kèm session; cách Claude xử lý phiên bị cắt sau `/umcp regenerate` do phía Claude quyết định.

## B. Claude Code (CLI)

Theo tài liệu Claude Code, thêm máy chủ HTTP có header Bearer:

```bash
claude mcp add --transport http minecraft https://mc.example.com/mcp/<mã> \
  --header "Authorization: Bearer <token>"
```

- Cùng máy với server Minecraft: URL có thể là `http://127.0.0.1:8765/mcp/<mã>` (mặc định plugin lắng nghe HTTP thường trên địa chỉ loopback, nên không cần reverse proxy).
- Máy khác: dùng URL HTTPS công khai, hoặc đường hầm SSH (`ssh -L 8765:127.0.0.1:8765 user@may-chu`) rồi dùng `http://127.0.0.1:8765/mcp/<mã>`.
- Kiểm tra trong Claude Code bằng `/mcp` hoặc `claude mcp list` (trạng thái Connected).
- Cấu hình dùng chung trong dự án (`.mcp.json`): **đừng ghi token vào file này** nếu file vào git. Tài liệu hỗ trợ biến môi trường:

  ```json
  {
    "mcpServers": {
      "minecraft": {
        "type": "http",
        "url": "https://mc.example.com/mcp/${UMCP_ENDPOINT_ID}",
        "headers": { "Authorization": "Bearer ${UMCP_TOKEN}" }
      }
    }
  }
  ```

- Tài liệu ghi truyền tải SSE đã lỗi thời; plugin ưu tiên Streamable HTTP và chỉ giữ SSE kiểu cũ (`transport.legacy-sse`) cho client cũ.

## Nguồn

- Anthropic, "Get started with custom connectors using remote MCP": <https://support.claude.com/en/articles/11175166-get-started-with-custom-connectors-using-remote-mcp>
- Claude Code, tài liệu về MCP: <https://code.claude.com/docs/en/mcp>
