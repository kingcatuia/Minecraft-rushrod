# Kết nối ChatGPT

> **Chưa kiểm chứng với nền tảng thật.** Hướng dẫn dựa trên tài liệu chính thức của OpenAI (đọc ngày 17-18/12/2026, ghi ở mục Nguồn). Chưa có lần nào ChatGPT được kết nối tới plugin này. Plugin **không** tuyên bố tương thích với ChatGPT cho đến khi có người thử thật và báo lại. Giao diện của ChatGPT thay đổi thường xuyên: hãy đối chiếu với trang chính thức.

## Điều cần biết trước

1. **Gói và nơi dùng.** Bài trợ giúp của OpenAI ghi kết nối MCP server tùy chỉnh dành cho **ChatGPT Business và Enterprise/Edu**; gói Pro "có thể kết nối với quyền đọc/lấy dữ liệu"; **Free và Plus không được nhắc đến**. Chỉ dùng trên **web** (không làm được trên di động). Không cần bật Developer Mode. Với Business, chỉ admin/owner tạo và công bố được; với Enterprise/Edu, admin/owner tạo và thử, chỉ admin/owner công bố. Nếu gói của bạn không có tính năng này, không có cách nào ép nó bật từ phía plugin.
2. **Server phải là địa chỉ HTTPS công khai** (hoặc dùng "Tunnel": Secure MCP Tunnel của OpenAI). ChatGPT không kết nối trực tiếp tới server cục bộ. Cổng mặc định `127.0.0.1:8765` của plugin vì thế không dùng trực tiếp được: xem [https-reverse-proxy.md](https-reverse-proxy.md).
3. **Kiểu xác thực.** Biểu mẫu của ChatGPT chỉ liệt kê **OAuth**, **No authentication** và **OAuth or no authentication**. Tài liệu **không** nhắc tới ô nhập Bearer token, API key hay header tùy chỉnh. Plugin này **không** có OAuth. Hệ quả: với ChatGPT cách khả dĩ duy nhất là chế độ **`endpoint-secret`** (địa chỉ URL ngẫu nhiên chính là bí mật) cùng lựa chọn "No authentication" phía ChatGPT.

Chế độ `endpoint-secret` **yếu hơn** chế độ Bearer: ai biết URL là dùng được; URL có thể xuất hiện trong log của reverse proxy, trong cấu hình plugin mà admin workspace ChatGPT xem được, hoặc trong ảnh chụp màn hình. Vì vậy chỉ nên bật nhóm tool `read` cho kết nối này, và đổi endpoint định kỳ bằng `/umcp regenerate endpoint confirm`.

## Phía plugin

1. Có reverse proxy/tunnel HTTPS trỏ về `127.0.0.1:8765`.
2. Trong `config.yml`:

   ```yaml
   server:
     host: "127.0.0.1"
     public-url: "https://mc.example.com"    # KHÔNG kèm /mcp
     trusted-proxies: ["127.0.0.1", "::1"]
   auth:
     mode: "endpoint-secret"
     endpoint-mode: "dynamic"                # bắt buộc với endpoint-secret
   ```

3. `/umcp restart`, sau đó `/umcp test`. Mục `http-probe` phải báo đường dẫn trần `/mcp` trả 404 (URL không có mã bí mật thì không dùng được).
4. Trong game, bằng tài khoản OP: `/umcp credentials` và bấm vào dòng Endpoint URL để sao chép URL đầy đủ (dạng `https://mc.example.com/mcp/<mã>`). Ở chế độ này không cần token.
5. Giữ `tools.groups.read.enabled: true` và các nhóm khác tắt (mặc định).

## Phía ChatGPT (các bước theo tài liệu của OpenAI)

1. Vào ChatGPT Plugins (`chatgpt.com/plugins`) → nút **+** → **Add custom MCP server**.
2. Nhập tên và (tùy chọn) mô tả. Mục **Connection**: dán Server URL (hoặc chọn Tunnel).
3. Mục **Authentication**: chọn **No authentication**.
4. Đọc cảnh báo rủi ro → **I understand and want to continue** → **Create as a plugin**.
5. Cài (install) plugin vừa tạo rồi dùng trong cuộc trò chuyện. Với workspace: **Plugins → Add → Create MCP plugin**.

## Xác nhận hành động

- ChatGPT tự phân biệt tool chỉ-đọc và tool ghi: theo tài liệu OpenAI, một tool được coi là chỉ-đọc **chỉ khi** nó khai báo chú thích `readOnlyHint`; tool không khai báo bị coi là hành động ghi và cần xác nhận. Các tool nhóm `read`, `admin` của plugin khai báo `readOnlyHint: true`; tool ghi khai báo `readOnlyHint: false` cùng `destructiveHint` / `idempotentHint`.
- Cách ChatGPT hiển thị và xử lý các chú thích đó trên thực tế **chưa được kiểm chứng**.
- Nếu bạn vẫn bật nhóm ghi, plugin còn một lớp xác nhận riêng (`require-confirmation: true` mặc định): lời gọi đầu chưa chạy mà trả về mã; admin phải `/umcp confirm <mã>` trong game. Hai lớp xác nhận này độc lập.

## Kiểm tra từ phía server

- `/umcp sessions` thấy một phiên mới; `audit.log` có `session.created` và `tool.call`.
- Sau `/umcp regenerate endpoint confirm` hoặc `all`, URL cũ trả 404 ngay; vào cấu hình plugin trong ChatGPT dán URL mới.

## Chưa biết / chưa thử

- ChatGPT có kết nối và gọi tool được với plugin này hay không.
- Cách ChatGPT xử lý phiên MCP bị cắt sau khi đổi endpoint.
- Plugin hỗ trợ cả Streamable HTTP và SSE kiểu cũ; tài liệu OpenAI ghi ChatGPT hỗ trợ "SSE and streaming HTTP". Chưa thử giao thức nào với ChatGPT.
- Nếu OpenAI sau này bổ sung Bearer/API key cho biểu mẫu, chế độ `bearer` (an toàn hơn) sẽ là lựa chọn nên dùng.

## Nguồn

- OpenAI, "Add custom MCP server": <https://developers.openai.com/api/docs/guides/custom-mcp-server>
- OpenAI Help, "Connecting custom MCP servers in ChatGPT": <https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt>
