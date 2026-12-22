# Endpoint URL và Access Token

> **Trạng thái:** cơ chế dưới đây đã được kiểm thử tự động ở lớp lõi (xác thực, lưu trữ, thu hồi, session) bằng test đơn vị và bằng SDK MCP chính thức trên server giả lập, và **đã chạy trên server Paper 1.21.11 thật** trong CI (tạo endpoint và token ban đầu, xác thực, token sai, regenerate, thu hồi, ngắt session, lưu cấu hình qua khởi động lại: các mục 2 và 7-14 của đặc tả). Chưa có người chơi thật nào thử trong game. Xem [bao-cao-kiem-thu.md](bao-cao-kiem-thu.md).

## 1. Hai thứ AI cần để kết nối

| | Endpoint URL | Access Token |
|---|---|---|
| Là gì | Địa chỉ HTTP(S) của cổng MCP, ví dụ `https://mc.example.com/mcp/AbC...` | Chuỗi bí mật `umcp_...` |
| Tạo bằng | 18 byte ngẫu nhiên từ `SecureRandom`, mã hóa base64url (24 ký tự) | 32 byte ngẫu nhiên (256 bit) từ `SecureRandom`, tiền tố `umcp_` |
| Gửi thế nào | Là địa chỉ client kết nối tới | Header `Authorization: Bearer <token>` |
| Đổi được không | Có (`/umcp regenerate endpoint`), ở chế độ `dynamic` | Có (`/umcp regenerate token`) |

Không có giá trị nào được ghi cứng trong mã nguồn hay trong `config.yml`: cả hai sinh ra ở lần chạy đầu tiên.

Đừng nhầm với **khóa API của nhà cung cấp AI** (OpenAI, Anthropic, Google) dùng cho AI Chat trong game. Đó là chuyện khác: Endpoint + Token để AI bên ngoài gọi **vào** server của bạn; khóa API để plugin gọi **ra** dịch vụ AI. Xem [ai-chat.md](ai-chat.md).

## 2. Chế độ xác thực (`auth.mode`)

| Chế độ | Client cần | Khi nào dùng |
|---|---|---|
| `bearer` (mặc định, khuyến nghị) | Endpoint URL + header `Authorization: Bearer <token>` | Mọi client cho phép đặt header (Claude Code, Gemini CLI, và các client MCP khác) |
| `endpoint-secret` | Chỉ Endpoint URL (mã ngẫu nhiên trong URL là bí mật) | Giao diện kết nối không cho nhập header hay token. **Yếu hơn:** URL có thể lọt vào log của proxy, lịch sử trình duyệt hay ảnh chụp màn hình. Nên chỉ bật nhóm tool chỉ-đọc |
| `both` | Cả URL bí mật lẫn token | Muốn hai lớp |

Chế độ endpoint (`auth.endpoint-mode`):

- `dynamic` (mặc định): endpoint là `<base-path>/<mã ngẫu nhiên>` và đổi được bằng `/umcp regenerate`.
- `fixed`: endpoint là đúng `<base-path>` (mặc định `/mcp`), chỉ đổi được token. Không dùng được với `auth.mode` là `endpoint-secret` hoặc `both` (cần mã bí mật trong URL); cấu hình sai kiểu này bị từ chối khi khởi động.

Mọi cách xác thực sai đều trả **401** kèm `WWW-Authenticate: Bearer realm="umcp"`. Token được so sánh bằng phép so sánh thời gian hằng (constant-time), không so sánh chuỗi thông thường.

## 3. Thông tin được lưu ở đâu

| Thông tin | Nơi lưu | Dạng lưu |
|---|---|---|
| Access Token | **Không lưu.** `credentials.json` chỉ có `SHA-256(muối ‖ token)`, muối ngẫu nhiên 16 byte, và một gợi ý gồm 4 ký tự đầu (ví dụ `umcp_AbCd…`) | Bản băm |
| Mã endpoint (chế độ `dynamic`) | `credentials.json` | **Chữ thường.** Plugin cần hiển thị lại URL cho admin nên không thể chỉ lưu bản băm |
| Token và URL mới tạo | Bộ nhớ của tiến trình server, tối đa `auth.reveal-window-seconds` giây (mặc định 900), hiện **một lần** rồi biến mất | Bộ nhớ |
| `connection-info.txt` | Thư mục plugin, chỉ sau `/umcp export` | Chữ thường, tự xóa (sau `reveal-window-seconds`, khi thông tin đổi, hoặc khi server dừng) |

Hệ quả cần biết:

- `credentials.json` được ghi bằng file tạm rồi đổi tên nguyên tử, quyền `rw-------` trên hệ thống POSIX. Vì nó chứa mã endpoint chữ thường, hãy coi nó như mật khẩu: **đặc biệt ở chế độ `endpoint-secret`, nơi mã đó chính là thông tin xác thực duy nhất.** Đừng đưa nó vào git, ảnh chụp màn hình hay bản sao lưu công khai.
- Token không thể xem lại sau khi hết thời gian hiển thị. Quên token thì tạo token mới (`/umcp regenerate token`).
- Nếu `credentials.json` bị hỏng, plugin đổi tên file hỏng thành `credentials.json.corrupt-*` và tạo thông tin xác thực **mới** (thông tin cũ không còn dùng được, AI client phải kết nối lại); log có cảnh báo. Nếu không đọc được file vì lỗi ổ đĩa, dịch vụ MCP không khởi động (không có gì lắng nghe) cho đến khi sửa được.
- Mỗi lần dịch vụ khởi động, plugin xóa `connection-info.txt` còn sót từ lần chạy trước.
- Thu hồi (`/umcp revoke`) được ghi vào file, nên **vẫn giữ nguyên hiệu lực sau khi khởi động lại server**.

## 4. Xem thông tin kết nối

Ai được xem: chỉ người có quyền `umcp.admin.credentials` (mặc định OP).

| Lệnh | Kết quả |
|---|---|
| `/umcp credentials` (trong game) | Endpoint URL (rút gọn trên khung chat, bấm vào để sao chép bản đầy đủ) và, nếu còn trong thời gian hiển thị, Access Token. Token chỉ hiện một lần, sau đó chỉ còn gợi ý |
| `/umcp credentials` (console/RCON) | URL đã che, token luôn ẩn, kèm gợi ý. **Console không bao giờ in bí mật** |
| `/umcp export` | Ghi `plugins/UniversalMinecraftMCP/connection-info.txt` chứa thông tin hiện có. Dùng khi chỉ có console. Có thể tắt bằng `auth.allow-export-file: false` |
| `/umcp status` | Thế hệ (`generation`), gợi ý token, số liệu. URL đã che |

Plugin không ghi token vào log hay console, không gửi token cho bên thứ ba, và lọc chuỗi giống token / khóa API khỏi mọi thứ ghi vào log và `audit.log`. Đường dẫn trong log được che thành `/mcp/{endpoint}`.

## 5. Dùng thông tin kết nối với một client MCP bất kỳ

Về nguyên tắc (theo đặc tả MCP, truyền tải Streamable HTTP): gửi `POST` JSON-RPC tới Endpoint URL, kèm

```
Authorization: Bearer umcp_...
Content-Type: application/json
Accept: application/json, text/event-stream
```

Gọi `initialize` trước, sau đó dùng header `Mcp-Session-Id` mà server trả về. Hướng dẫn từng nền tảng: [Claude](ket-noi-claude.md), [ChatGPT](ket-noi-chatgpt.md), [Gemini](ket-noi-gemini.md). Với client cũ chỉ biết SSE, plugin còn có kênh SSE kiểu cũ (`<endpoint>/sse`, bật bởi `transport.legacy-sse`).

## 6. Địa chỉ công khai

Endpoint mà plugin hiển thị được dựng từ `server.public-url` (nếu đặt) hoặc từ địa chỉ đang lắng nghe. Để AI trên internet vào được bạn cần HTTPS công khai: đặt `server.public-url: "https://mc.example.com"` (không kèm `/mcp`) và xem [https-reverse-proxy.md](https-reverse-proxy.md).

## 7. Khi cần đổi hoặc thu hồi

Xem [regenerate.md](regenerate.md): `/umcp regenerate` tạo thông tin mới và vô hiệu ngay thông tin cũ (kể cả các phiên đã xác thực), còn `/umcp revoke` chỉ tắt mà không tạo mới.
