# Cài đặt

> **Trạng thái:** plugin đã chạy trên **Paper 1.21.11** trong CI (16 mục kiểm thử của đặc tả đạt; xem [bao-cao-kiem-thu.md](bao-cao-kiem-thu.md)), và 11 trong 12 mục AI Chat (`@ai`) cũng đã chạy trên Paper ngày 22 và 23-12-2026 với client do script điều khiển và AI giả lập. Chưa có người chơi thật nào thử trong game, và chưa gọi dịch vụ AI thật. Nếu gặp khác biệt so với mô tả ở đây, hãy tin server của bạn hơn tài liệu và báo lại.

## 1. Yêu cầu

| Thành phần | Yêu cầu |
|---|---|
| Server | **Paper** (không phải Spigot/CraftBukkit: plugin dùng API riêng của Paper như `AsyncChatEvent`). Plugin biên dịch theo API Paper **1.21.11**, `api-version: '1.21'`. |
| Phiên bản Paper đã kiểm thử | **Chưa có phiên bản nào.** Paper 26.x (đánh số theo năm, dùng Java 25): plugin biên dịch được với API 26.4.1 (bản alpha) nhưng chưa được nạp thử trên server 26.x. Folia không được hỗ trợ (plugin không khai báo `folia-supported`). |
| Java | 21 trở lên (Paper 1.21.x chạy trên Java 21). Bản JDK/JRE phải có module `jdk.httpserver` (có trong các bản JDK thông thường như Temurin, Oracle, Microsoft; một số runtime đã cắt gọn bằng `jlink` thì không có). |
| Mạng | Mặc định plugin chỉ lắng nghe `127.0.0.1:8765`. AI trên đám mây (Claude, ChatGPT, Gemini) cần một địa chỉ HTTPS công khai, xem [https-reverse-proxy.md](https-reverse-proxy.md). AI Chat trong game cần server gọi ra được tới dịch vụ AI bạn chọn (cổng 443). |
| Quyền | Tài khoản OP trong game (hoặc quyền `umcp.admin*` qua plugin quản lý quyền) để dùng lệnh. |

Plugin không cần plugin nào khác và không mang theo thư viện bên thứ ba (lõi chỉ dùng JDK).

## 2. Lấy file JAR

Tên file: `UniversalMinecraftMCP.jar` (không kèm số phiên bản).

File này **đã được build** bằng Maven trên GitHub Actions (mục *Artifacts* của lần chạy `build`: `UniversalMinecraftMCP-jar`) và đã được nạp vào Paper 1.21.11 trong CI. Xem [build-va-ci.md](build-va-ci.md) để lấy từ GitHub hoặc tự build (`mvn -B package`).

## 3. Cài đặt

1. Dừng server (hoặc chấp nhận `/reload` không được khuyến nghị; hãy khởi động lại cho sạch).
2. Chép `UniversalMinecraftMCP.jar` vào thư mục `plugins/`.
3. Khởi động server.
4. Trong console tìm các dòng của plugin. Khi mọi thứ ổn:

   ```
   [UniversalMinecraftMCP] Dịch vụ MCP đang lắng nghe tại ...
   [UniversalMinecraftMCP] Lần chạy đầu tiên: đã tạo thông tin xác thực mới. Console không in thông tin bí mật: hãy chạy /umcp credentials trong game bằng tài khoản OP, hoặc /umcp export.
   [UniversalMinecraftMCP] AI chat đang tắt; provider: -
   ```

   (Nếu đặt `language: "en"` trong `config.yml`, dòng sẽ bằng tiếng Anh.)

5. Plugin tạo thư mục `plugins/UniversalMinecraftMCP/` gồm:

   | File | Nội dung |
   |---|---|
   | `config.yml` | Cấu hình có chú thích. Sửa rồi chạy `/umcp restart`. |
   | `credentials.json` | Trạng thái xác thực: chỉ có **bản băm** của token (SHA-256 + muối), gợi ý ngắn để nhận ra token, mã endpoint, số thế hệ. Không chứa token. |
   | `audit.log` (và bản xoay vòng) | Nhật ký kiểm toán dạng JSON từng dòng, đã lọc bí mật. |
   | `connection-info.txt` | Chỉ xuất hiện sau `/umcp export`; chứa bí mật; tự xóa. |

Không có endpoint hay token nào được ghi cứng trong mã nguồn: cả hai được tạo ngẫu nhiên ở lần chạy đầu.

## 4. Lấy Endpoint URL và Access Token

Console **không bao giờ in** token hay đường dẫn bí mật. Cách lấy:

- **Trong game, bằng tài khoản OP:** chạy `/umcp credentials`. Ở lần chạy đầu (và ngay sau `/umcp regenerate`), lệnh hiện Endpoint URL đầy đủ và Access Token. Token **chỉ hiện một lần** và chỉ trong `auth.reveal-window-seconds` (mặc định 900 giây) kể từ lúc tạo.
- **Từ console hoặc khi không vào game được:** chạy `/umcp export`. Plugin ghi `plugins/UniversalMinecraftMCP/connection-info.txt` (quyền riêng tư trên hệ thống hỗ trợ POSIX), file tự xóa sau `reveal-window-seconds`, khi thông tin xác thực đổi, hoặc khi server dừng. Có thể tắt bằng `auth.allow-export-file: false`.
- Nếu token đã hết thời gian hiển thị (hoặc server đã khởi động lại): token không thể xem lại vì chỉ lưu bản băm. Chạy `/umcp regenerate token confirm` để tạo token mới. Xem [regenerate.md](regenerate.md).

Chi tiết: [endpoint-va-token.md](endpoint-va-token.md).

## 5. Kiểm tra bằng `/umcp test`

Lệnh chạy các kiểm tra thật trên hệ thống đang chạy (không gửi token sai nên không làm bạn bị khóa IP, và không liên lạc với bên thứ ba):

| Kiểm tra | Ý nghĩa |
|---|---|
| `config` | Cấu hình hợp lệ; liệt kê giá trị sai đã được thay bằng giá trị an toàn |
| `credentials`, `credentials-file` | Có token/endpoint đang hoạt động; `credentials.json` tồn tại và chỉ chứa bản băm |
| `listener` | Cổng TCP đang nhận kết nối |
| `http-probe` | Một request **không** kèm token bị từ chối 401 (chứng tỏ xác thực đang được áp dụng); ở chế độ `endpoint-secret` thì đường dẫn trần phải trả 404 |
| `mcp-initialize`, `mcp-tools-list` | Gọi thẳng bộ máy MCP: `initialize` rồi `tools/list`, số tool khớp registry |
| `tools` | Bao nhiêu tool đang hiển thị với AI (nhóm tắt thì ẩn) |
| `main-thread` | Một tác vụ chạy được trên luồng chính của server (cảnh báo nếu chậm hơn 250 ms) |
| `tls`, `client-address` | Tình trạng HTTPS / reverse proxy, cảnh báo khi dùng proxy mà `trusted-proxies` trống |
| `ai-chat` | Nhà cung cấp AI Chat đã cấu hình đủ chưa (kiểm tra kết nối thật dùng `/umcp chat status`) |

`/umcp test` chỉ chứng minh plugin nhận và xác thực request ở máy chủ. Nó **không** chứng minh một nền tảng AI cụ thể kết nối được.

## 6. Cho AI kết nối

1. Đặt HTTPS công khai phía trước (nếu AI chạy trên đám mây): [https-reverse-proxy.md](https-reverse-proxy.md).
2. Làm theo hướng dẫn nền tảng: [Claude](ket-noi-claude.md), [ChatGPT](ket-noi-chatgpt.md), [Gemini](ket-noi-gemini.md). Các hướng dẫn này dựa trên tài liệu chính thức; **chưa được thử với nền tảng thật**.
3. Mặc định chỉ nhóm tool `read` (chỉ đọc) được bật. Muốn AI thao tác trên server, bật nhóm trong `config.yml` (`tools.groups.<nhóm>.enabled: true`) rồi `/umcp restart`. Với client MCP bên ngoài, nhóm không phải `read` mặc định còn cần bạn duyệt từng lần bằng `/umcp confirm <mã>` (`require-confirmation`); nên chạy `/umcp pending` trước để xem đúng tham số, vì thông báo ở console chỉ nêu mã và tên công cụ. Lời gọi không bao giờ được phép (lệnh, block, vật phẩm bị cấm; vượt giới hạn) bị từ chối ngay, không xuất hiện trong danh sách đó.

## 7. Cập nhật và gỡ

- **Cập nhật:** thay JAR rồi khởi động lại. `config.yml` và `credentials.json` được giữ nguyên, token và endpoint không đổi. Plugin không ghi đè `config.yml` khi cập nhật; khóa mới có thêm ở bản sau sẽ dùng giá trị mặc định cho đến khi bạn thêm vào file (so sánh với `config.yml` mẫu trong JAR). Plugin chỉ ghi lại `config.yml` khi bạn dùng `/umcp chat on|off|provider`; thao tác ghi dùng file tạm rồi đổi tên nguyên tử và giữ quyền truy cập file cũ. Việc chú thích có được giữ nguyên khi ghi hay không phụ thuộc Paper/Bukkit và **chưa được kiểm chứng**, vì vậy hãy sao lưu `config.yml` trước khi dùng các lệnh đó.
- **Gỡ:** xóa JAR. Muốn xóa sạch, xóa luôn thư mục `plugins/UniversalMinecraftMCP/`. Trước đó nên `/umcp revoke all confirm` để chắc chắn mọi AI client bị ngắt.
- **Đặt lại toàn bộ thông tin xác thực:** dừng server, xóa `credentials.json`, khởi động lại (plugin tạo lại như lần đầu). Cách nhẹ nhàng hơn là `/umcp regenerate all confirm`.

## 8. Xử lý sự cố

| Triệu chứng | Nguyên nhân thường gặp và cách xử lý |
|---|---|
| Plugin không nạp, log báo thiếu lớp/phương thức, dòng "Server này có vẻ không tương thích" | Phiên bản Paper khác API 1.21.11 mà plugin dùng (ví dụ Paper 26.x chưa kiểm chứng, hoặc server quá cũ). Plugin tự tắt. Báo lại phiên bản Paper cùng log. |
| "Không đọc được config.yml ... Plugin giữ trạng thái tắt" | `config.yml` sai cú pháp YAML (thường do thụt lề hoặc dấu tab). Log nêu dòng và cột. Sửa rồi khởi động lại server. |
| "Dịch vụ MCP không khởi động được: server.host '...' is reachable from other machines but TLS is off ..." | Bạn đặt `server.host` là địa chỉ không phải loopback mà không bật TLS. Dùng `127.0.0.1` kèm reverse proxy/tunnel HTTPS, hoặc bật `server.tls`. Cách cuối: `server.allow-insecure-public-bind: true` (token đi dạng chữ rõ). |
| Lỗi "Address already in use" | Cổng `server.port` (mặc định 8765) đang bị chương trình khác dùng. Đổi `server.port`, rồi `/umcp restart`. |
| Log có `config.yml: 'xyz' is not a setting of this plugin (typo?)` | Khóa gõ sai nên bị bỏ qua (dùng mặc định). Sửa tên khóa; cảnh báo chỉ nêu tên khóa, không nêu giá trị. |
| `/umcp` báo thiếu quyền | Chỉ OP hoặc người có quyền (`umcp.admin`, `umcp.admin.credentials`, `umcp.admin.confirm`, `umcp.chat.use`, `umcp.chat.admin`). Cấp bằng plugin quản lý quyền như LuckPerms. |
| `/umcp credentials` không còn hiện token | Hết thời gian hiển thị hoặc server đã khởi động lại. Chạy `/umcp regenerate token confirm`. |
| AI client nhận **401** | Token/endpoint sai, đã bị đổi hoặc thu hồi. Lấy thông tin mới và kết nối lại. Sai nhiều lần liên tiếp sẽ bị khóa IP (xem 429). |
| AI client nhận **403** | Request từ trình duyệt có header `Origin` không nằm trong `security.allowed-origins`. Client không phải trình duyệt không gửi `Origin`. |
| AI client nhận **404** | Đường dẫn sai (thiếu mã endpoint), đã đổi endpoint, hoặc dùng kênh SSE kiểu cũ khi `transport.legacy-sse: false`. |
| AI client nhận **429** | Vượt giới hạn tần suất hoặc IP đang bị khóa tạm vì sai xác thực (`security.failed-auth`). Đợi hết thời gian khóa. Nếu dùng proxy mà mọi client có cùng địa chỉ proxy, kiểm tra `server.trusted-proxies`. |
| `tools/list` rỗng | Mọi nhóm tool đang tắt. Bật nhóm trong `tools.groups`. |
| Tool báo timeout | Luồng chính của server đang bận hơn `tools.timeout-ms` (mặc định 8 giây). Server không bị treo vì việc này; xem `main-thread` trong `/umcp test`. |
| Quên token | Không xem lại được. Tạo mới bằng `/umcp regenerate token confirm`. |

Bật `logging.debug: true` để có thêm log chẩn đoán (vẫn không ghi token hay API key).
