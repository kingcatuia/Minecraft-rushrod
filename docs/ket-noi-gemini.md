# Kết nối Gemini (và Antigravity)

> **Chưa kiểm chứng với nền tảng thật.** Hướng dẫn dựa trên tài liệu chính thức của Google (đọc ngày 17-18/12/2026, ghi ở mục Nguồn). Chưa có lần nào Gemini, Gemini CLI hay Antigravity được kết nối tới plugin này. Plugin **không** tuyên bố tương thích với Gemini cho đến khi có người thử thật và báo lại. Các sản phẩm của Google đang đổi nhanh (Gemini CLI đã được thay bằng Antigravity CLI): hãy đối chiếu với trang chính thức.

## Các đường kết nối theo tài liệu

| Đường | Tài liệu nói gì | Khả năng dùng với plugin này |
|---|---|---|
| **Ứng dụng web Gemini** (`gemini.google.com` → Settings → Connected Apps) | Cho thêm "custom app" bằng **URL của MCP server**; dùng được trên web và di động sau khi kết nối. Điều kiện: từ 18 tuổi và ở Mỹ, tài khoản Google **cá nhân** (tài khoản công việc/trường học chưa hỗ trợ), bật History, URL tuân theo đặc tả MCP, chỉ tiếng Anh. Nếu server không hỗ trợ Dynamic Client Registration, có mục "Show more" dưới "Advanced features" để "nhập credentials" | **Chưa rõ.** Trang không nói rõ có nhận Bearer token tĩnh hay server không xác thực hay không; "credentials" có vẻ dành cho OAuth. Plugin **không** có OAuth/DCR. Chỉ có thể thử chế độ `endpoint-secret` (như ChatGPT) và xem Google có chấp nhận không |
| **Gemini CLI** | Cấu hình `mcpServers` với `httpUrl` (Streamable HTTP) và `headers` (ví dụ `Authorization: Bearer ...`) | Khớp chế độ `bearer`. **Lưu ý:** trang Google ghi Gemini CLI đã được **Antigravity CLI thay thế từ 18/06/2026** cho người dùng gói miễn phí và Google One; hãy kiểm tra bạn còn dùng được không |
| **Antigravity (IDE và CLI)** | Cấu hình `serverUrl` (hoặc `url`) và `headers`; hỗ trợ stdio và Streamable HTTP; **không** hỗ trợ SSE kiểu cũ, `httpUrl`, `sseUrl` | Khớp chế độ `bearer` (Streamable HTTP là truyền tải chính của plugin) |

Hai công cụ dòng lệnh/IDE chạy **trên máy của bạn**, nên chúng tới server theo đường mạng của máy bạn (khác với Claude/ChatGPT chạy từ đám mây):

- Cùng máy với server Minecraft: `http://127.0.0.1:8765/mcp/<mã>`.
- Máy khác: URL HTTPS công khai ([https-reverse-proxy.md](https-reverse-proxy.md)), hoặc đường hầm SSH: `ssh -L 8765:127.0.0.1:8765 user@may-chu`, rồi dùng địa chỉ `127.0.0.1` ở trên.

## Phía plugin (cho Gemini CLI / Antigravity)

Cấu hình mặc định đã dùng được (`auth.mode: "bearer"`, nghe ở `127.0.0.1:8765`). Trong game, bằng tài khoản OP: `/umcp credentials` để lấy Endpoint URL và token (token hiện một lần). Chỉ bật nhóm tool cần dùng; mặc định chỉ `read`.

## Gemini CLI

Theo tài liệu Gemini CLI, thêm bằng lệnh:

```bash
gemini mcp add --transport http --header "Authorization: Bearer <token>" minecraft http://127.0.0.1:8765/mcp/<mã>
gemini mcp list
```

Hoặc trong `settings.json` (người dùng: `~/.gemini/settings.json`; dự án: `.gemini/settings.json`):

```json
{
  "mcpServers": {
    "minecraft": {
      "httpUrl": "http://127.0.0.1:8765/mcp/<mã>",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

- Tùy chọn `timeout` (mili giây) có thể thêm vào; theo tài liệu mặc định là 600000.
- Giữ nguyên `trust` ở mặc định `false`. Theo tài liệu, đặt `true` sẽ **bỏ qua mọi xác nhận gọi tool** của server đó.
- Đừng đưa `settings.json` chứa token vào git.

## Antigravity

Theo tài liệu Antigravity:

- CLI: `agy mcp add --type http -H "Authorization: Bearer <token>" minecraft http://127.0.0.1:8765/mcp/<mã>`
- IDE: panel agent → **MCP Servers** → **Manage MCP Servers** → **View raw config** để sửa `mcp_config.json`. Vị trí tệp: toàn cục `~/.gemini/config/mcp_config.json`, theo dự án `<dự án>/.agents/mcp_config.json`.
- Khóa JSON:

  ```json
  {
    "mcpServers": {
      "minecraft": {
        "serverUrl": "http://127.0.0.1:8765/mcp/<mã>",
        "headers": { "Authorization": "Bearer <token>" }
      }
    }
  }
  ```

- Tài liệu ghi tool MCP chưa được cấu hình sẵn sẽ chạy ở chế độ **Ask** (yêu cầu bạn duyệt). Thời gian chờ mặc định: 300 giây khi kết nối/liệt kê tool, 180 giây mỗi lần gọi tool.
- Đừng đưa `mcp_config.json` chứa token vào git.

## Ứng dụng web Gemini

Nếu bạn đủ điều kiện (xem bảng trên), có thể thử:

1. Đặt chế độ `endpoint-secret` như trong [ket-noi-chatgpt.md](ket-noi-chatgpt.md) (cần HTTPS công khai; `public-url`, `trusted-proxies`; chỉ bật nhóm `read`).
2. `gemini.google.com` → Settings → Connected Apps → thêm custom app → dán Endpoint URL.
3. Nếu Google đòi "credentials" mà bạn không có gì để nhập (plugin không có OAuth), đường này **không dùng được** với plugin hiện tại.

Mình không khẳng định đường này hoạt động; chưa ai thử.

## Kiểm tra từ phía server

- `/umcp sessions` có phiên mới; `audit.log` có `session.created` và `tool.call`.
- Nếu lỗi: bảng xử lý sự cố trong [cai-dat.md](cai-dat.md) (401, 404, 429...).
- Sau `/umcp regenerate`, cập nhật URL/token trong cấu hình của công cụ ([regenerate.md](regenerate.md)).

## Chưa biết / chưa thử

- Gemini CLI, Antigravity hay ứng dụng web Gemini có kết nối và gọi tool được với plugin này hay không (chưa thử cái nào).
- Ứng dụng web Gemini có chấp nhận server dùng URL bí mật hoặc Bearer token tĩnh hay không (tài liệu không nói).
- Gói/khu vực/độ tuổi của bạn có đủ điều kiện dùng Connected Apps hay không.

## Nguồn

- Google, Gemini Apps Help (trang về thêm "custom app" bằng URL của MCP server): <https://support.google.com/gemini/answer/17209137>
- Gemini CLI, "MCP servers with Gemini CLI": <https://geminicli.com/docs/tools/mcp-server/>
- Antigravity, "Model Context Protocol (MCP)": <https://antigravity.google/docs/ide-mcp>
- Google Cloud, "Configure MCP in an AI application" (ghi chú Gemini CLI được thay bằng Antigravity CLI): <https://docs.cloud.google.com/mcp/configure-mcp-ai-application>
