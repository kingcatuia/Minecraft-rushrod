# Universal Minecraft MCP Connector (UMCP)

Plugin Java (Paper) nối các nền tảng AI với server Minecraft qua giao thức **MCP**, bằng một **Endpoint URL + Access Token** mà admin xem, đổi và thu hồi được ngay trong game. Ngoài ra người chơi có thể gõ `@ai <câu hỏi>` trong chat để nói chuyện với AI và nhờ AI thao tác trên server.

Tác giả: **King Cat Uia** (cộng đồng UIA CAT). English summary: [README.en.md](README.en.md).
ai:claude sonnet 5.5 max

---

## Trạng thái hiện tại (đọc trước khi dùng)

Dự án này **đã build ra file JAR trên GitHub Actions** (Maven, `paper-api` thật) và **đã chạy trên một server Paper thật (1.21.11) trong CI**: 16 mục kiểm thử của đặc tả đều đạt (lần gần nhất 24-12-2026) và **11 trên 12 mục kiểm thử AI Chat (`@ai`) đạt** (22 và 23-12-2026, với AI giả lập và client Minecraft do script điều khiển). **Còn một mục bắt buộc chưa chạy: mục 5, "AI thật trả lời"**, vì cần khóa API của chính bạn; và chưa có người chơi thật nào thử plugin. Bảng dưới đây ghi đúng những gì đã và chưa được kiểm chứng.

| Hạng mục | Tình trạng |
|---|---|
| Mã nguồn: lõi MCP, xác thực, `/umcp regenerate`, AI Chat, công cụ Minecraft, lệnh `/umcp` | Đã viết đầy đủ |
| Lõi `umcp-core` (Java thuần, không phụ thuộc Minecraft) | Biên dịch không cảnh báo; 194 test đơn vị và các kịch bản E2E bằng SDK MCP chính thức (Python 76/76, TypeScript 47/47) chạy xanh, kể cả trên GitHub Actions bằng Maven, nhưng trên server **giả lập**. Số liệu: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) |
| Phần Paper: logic thuần (phân quyền lệnh, chính sách block/lệnh, cấu hình, luồng game thread...) | 132 test đơn vị (xanh bằng Maven trên GitHub Actions) và kiểm tra đột biến |
| Phần Paper: các lớp gọi trực tiếp Bukkit/Paper (`UmcpPlugin`, `UmcpCommand`, `PaperTools`, `ChatListener`...) | Biên dịch được với `paper-api` 1.21.11 thật và **đã chạy trên Paper 1.21.11** cho các đường mã mà 16 mục kiểm thử và 11 mục AI Chat đi qua (gồm bộ lắng nghe chat `@ai`, quyền Bukkit, `/umcp` do người chơi gõ và cả 19 công cụ Minecraft: 18 công cụ AI Chat được phép dùng qua `@ai`, `run_command` qua cổng MCP ngoài). **Chưa chạy:** quyền của người chơi thật qua LuckPerms |
| File `UniversalMinecraftMCP.jar` | **Đã build** trên GitHub Actions (mục *Artifacts* của lần chạy `build`, khoảng 418 KB) và **đã được nạp vào Paper 1.21.11 build 133** trong CI. Cách lấy/tạo: [docs/build-va-ci.md](docs/build-va-ci.md) |
| 16 bài kiểm thử của đặc tả trên Paper thật | **16/16 đạt** (154 kiểm tra, thêm 6 kiểm tra phụ khi server tạm dừng; 0 lỗi) trên Paper 1.21.11 build 133, tự động trên GitHub Actions, lần gần nhất ngày 26-12-2026 (có thi hành thật `run_command` và từ chối ngay các lệnh bị cấm). Giới hạn: không có người chơi thật vào, chế độ offline, thế giới phẳng; qua cổng ngoài mới thi hành thành công nhóm `read`, `set_time` và `run_command` (hai công cụ ghi này đều qua phê duyệt), còn `set_block`, `fill_blocks`, `give_item` ở cổng này mới thử phần từ chối; chưa thử TLS/reverse proxy. Chi tiết: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) |
| 12 bài kiểm thử của AI Chat | **11/12 đạt** (172 kiểm tra, 0 lỗi) trên Paper 1.21.11 build 133, tự động trên GitHub Actions, lần gần nhất ngày 26-12-2026: các client Minecraft do script điều khiển (mineflayer) tự gõ `@ai` và lệnh `/umcp`, nhà cung cấp AI là **máy chủ giả lập**. **Mục 5 (AI thật trả lời) chưa chạy.** Chi tiết và giới hạn: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) |
| Kết nối ChatGPT / Claude / Gemini | **Chưa thử với nền tảng thật.** Hướng dẫn dựa trên tài liệu chính thức, ghi rõ nguồn |
| Gọi OpenAI / Anthropic / Gemini cho AI Chat | **Chưa gọi dịch vụ thật** (không có API key để thử); mới thử với máy chủ giả lập, kể cả trên Paper thật |
| Phiên bản Paper đã kiểm thử | Chỉ **Paper 1.21.11 build 133** (Java 21). Plugin cũng biên dịch được với API 26.4.1 (bản alpha) nhưng chưa nạp thử trên server 26.x |

Cho đến khi các mục "chưa" ở trên được làm xong, đừng xem đây là bản đã hoàn thành.

---

## Plugin làm được gì

- **Cổng MCP**: máy chủ HTTP nhúng, nói giao thức MCP (`initialize`, `tools/list`, `tools/call`) qua Streamable HTTP, kèm SSE kiểu cũ cho client chưa hỗ trợ. Nhiều client kết nối cùng lúc.
- **Endpoint + Token do admin quản lý**: tạo ngẫu nhiên bằng bộ sinh số an toàn, chỉ lưu bản băm, hiển thị cho admin trong game, đổi bằng `/umcp regenerate`. Đổi xong, thông tin cũ **vô hiệu ngay**, kể cả các phiên đã xác thực trước đó. Xem [docs/regenerate.md](docs/regenerate.md).
- **19 công cụ Minecraft thật** (không dữ liệu giả), chia theo nhóm quyền, mặc định chỉ bật nhóm chỉ-đọc.
- **AI Chat trong game** (`@ai ...`): AI gọi công cụ và thực thi ngay, không chờ admin duyệt; quyền hạn do cấu hình và permission quyết định. Xem [docs/ai-chat.md](docs/ai-chat.md).
- **Không chặn luồng chính của server**: mọi việc mạng chạy ngoài server thread; thao tác Minecraft được chuyển về luồng chính có giới hạn thời gian chờ.

## Cài nhanh

1. Lấy file `UniversalMinecraftMCP.jar` (xem [docs/build-va-ci.md](docs/build-va-ci.md)) và chép vào thư mục `plugins/` của server Paper.
2. Khởi động server. Plugin tạo `plugins/UniversalMinecraftMCP/config.yml` và thông tin xác thực lần đầu.
3. Vào game bằng tài khoản OP, chạy `/umcp credentials` để thấy Endpoint URL và Access Token (token chỉ hiện một lần).
4. Chạy `/umcp test` để kiểm tra tự động.
5. Làm theo hướng dẫn nền tảng bạn dùng: [Claude](docs/ket-noi-claude.md), [ChatGPT](docs/ket-noi-chatgpt.md), [Gemini](docs/ket-noi-gemini.md). Các nền tảng chạy trên đám mây cần HTTPS công khai: [docs/https-reverse-proxy.md](docs/https-reverse-proxy.md).

Chi tiết: [docs/cai-dat.md](docs/cai-dat.md).

## Lệnh

Tất cả lệnh nằm dưới `/umcp`. Mặc định chỉ OP dùng được; người khác cần được cấp quyền bằng plugin quản lý quyền (ví dụ LuckPerms).

| Lệnh | Quyền cần | Việc làm |
|---|---|---|
| `/umcp` | không | Trợ giúp, chỉ liệt kê lệnh bạn dùng được |
| `/umcp status` | `umcp.admin` | Trạng thái dịch vụ, địa chỉ (đã che), số liệu |
| `/umcp credentials` | `umcp.admin.credentials` | Xem Endpoint URL; token chỉ hiện khi vừa tạo |
| `/umcp regenerate [token\|endpoint\|all] [confirm]` | `umcp.admin.credentials` | Tạo thông tin mới, vô hiệu thông tin cũ và cắt mọi phiên cũ |
| `/umcp revoke [token\|endpoint\|all] [confirm]` | `umcp.admin.credentials` | Thu hồi mà không tạo mới |
| `/umcp export` | `umcp.admin.credentials` | Ghi thông tin kết nối ra file riêng tư, tự xóa |
| `/umcp restart` | `umcp.admin` | Đọc lại `config.yml` và khởi động lại dịch vụ MCP |
| `/umcp tools` | `umcp.admin` | Các nhóm tool và trạng thái bật/tắt |
| `/umcp test` | `umcp.admin` | Chạy kiểm tra kết nối tự động |
| `/umcp sessions` | `umcp.admin` | Các MCP client đang kết nối |
| `/umcp pending`, `confirm <id>`, `deny <id>` | `umcp.admin.confirm` | Duyệt yêu cầu của **MCP client bên ngoài** (không áp dụng cho AI Chat) |
| `/umcp chat` | `umcp.chat.use` | Xem trạng thái AI Chat của bạn |
| `/umcp chat clear` | `umcp.chat.use` | Xóa hội thoại AI của chính bạn |
| `/umcp chat status\|on\|off\|provider [id]`, `chat clear <người chơi\|all>` | `umcp.chat.admin` | Quản trị AI Chat |

Console chỉ chạy được các lệnh quản trị và **không bao giờ in token**: muốn xem thông tin kết nối, dùng `/umcp credentials` trong game hoặc `/umcp export`.

## Quyền cho AI Chat

Người chơi cần `umcp.chat.use` để gõ `@ai`. Việc AI được làm gì thay họ phụ thuộc quyền `umcp.chat.tools.<nhóm>`: `read` (mặc định mọi người), `chat`, `player`, `world`, `admin` (mặc định OP). Nhóm `console` không bao giờ dùng được từ AI Chat. Chi tiết và cách phối hợp ba lớp giới hạn: [docs/ai-chat.md](docs/ai-chat.md).

## Công cụ Minecraft

| Nhóm | Công cụ | Mặc định |
|---|---|---|
| `read` | `server_info`, `list_players`, `get_player_info`, `list_worlds`, `get_block`, `get_highest_block`, `scan_area` | Bật |
| `chat` | `broadcast_message`, `send_message` | Tắt |
| `admin` | `list_plugins` | Tắt |
| `player` | `teleport_player`, `kick_player`, `set_gamemode`, `give_item` | Tắt |
| `world` | `set_time`, `set_weather`, `set_block`, `fill_blocks` | Tắt |
| `console` | `run_command` (danh sách lệnh cho phép mặc định rỗng) | Tắt |

Muốn AI thao tác trên server, admin phải bật nhóm tương ứng trong `config.yml` (`tools.groups.<nhóm>.enabled: true`). Công cụ không bao giờ nạp thêm chunk. Công cụ đặt block ghi thẳng vào thế giới, **không đi qua plugin bảo vệ vùng** (WorldGuard...).

## Bảo mật

- Token tạo bằng `SecureRandom` (256 bit), chỉ lưu `SHA-256(muối + token)`; không ghi token vào log hay console, không gửi cho bên thứ ba.
- Mặc định chỉ lắng nghe `127.0.0.1`. Để AI trên internet vào được, đặt reverse proxy/tunnel HTTPS phía trước ([docs/https-reverse-proxy.md](docs/https-reverse-proxy.md)). Nếu đặt địa chỉ lắng nghe công khai mà không bật TLS, dịch vụ MCP từ chối khởi động (trừ khi bạn tự đặt `server.allow-insecure-public-bind: true`).
- Giới hạn tốc độ theo IP, khóa IP khi sai xác thực nhiều lần, kiểm tra `Origin`, giới hạn kích thước request.
- Lệnh quản trị chỉ chạy với người có quyền. Công cụ `run_command` (nhóm `console`) mặc định tắt, không bao giờ dùng được từ AI Chat, và luôn từ chối các lệnh `umcp`, `op`, `deop`, `stop`, `restart`, `reload`, `execute`, `function`, `return`, `schedule`, `debug`, `sudo`, `datapack`, `whitelist`, `ban`... dù admin có ghi nhầm chúng vào danh sách cho phép. Ngoài các lệnh chỉ hiện chữ (`say`, `msg`...), lệnh nhắc đến block hay vật phẩm bị cấm (như command block) cũng bị từ chối.
- Lời gọi không bao giờ được phép (lệnh, block, vật phẩm bị cấm; vượt giới hạn) bị từ chối ngay, không tạo yêu cầu chờ admin duyệt.
- Nhật ký kiểm toán `audit.log` ghi các sự kiện quan trọng, mọi giá trị đều được lọc bí mật trước khi ghi; không ghi token.
- `config.yml` mẫu có kiểm thử tự động bảo đảm khớp với mặc định của code, và không chứa khóa bí mật.

## Tài liệu

| Tài liệu | Nội dung |
|---|---|
| [docs/cai-dat.md](docs/cai-dat.md) | Cài đặt, lần chạy đầu, cập nhật, xử lý sự cố |
| [docs/endpoint-va-token.md](docs/endpoint-va-token.md) | Endpoint và Access Token: khái niệm, xem, lưu trữ, chế độ xác thực |
| [docs/regenerate.md](docs/regenerate.md) | `/umcp regenerate` và `/umcp revoke`: chính xác chúng làm gì |
| [docs/ket-noi-claude.md](docs/ket-noi-claude.md), [docs/ket-noi-chatgpt.md](docs/ket-noi-chatgpt.md), [docs/ket-noi-gemini.md](docs/ket-noi-gemini.md) | Hướng dẫn từng nền tảng (theo tài liệu chính thức, chưa kiểm chứng thực tế) |
| [docs/ai-chat.md](docs/ai-chat.md) | AI Chat trong game |
| [docs/https-reverse-proxy.md](docs/https-reverse-proxy.md) | HTTPS, reverse proxy, tunnel, `trusted-proxies` |
| [docs/build-va-ci.md](docs/build-va-ci.md) | Build JAR, GitHub Actions, build cho Paper 26.x |
| [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) | Báo cáo kiểm thử trung thực và phiếu kiểm thử thực tế |

## Cấu trúc dự án

```
pom.xml                  Maven cha
umcp-core/               Lõi Java thuần: MCP, xác thực, credentials, session, AI Chat engine, provider adapter
umcp-paper/              Plugin Paper: lệnh /umcp, công cụ Minecraft, bộ lắng nghe chat; đóng gói lõi vào JAR
scripts/e2e/             Kịch bản kiểm thử đầu-cuối bằng SDK MCP chính thức
docs/                    Tài liệu
```

## Giấy phép

Dự án sử dụng **UMCP Free Redistribution License (UMCP-FRL) v1.0** — giấy phép riêng của tác giả, không phải giấy phép mã nguồn mở được OSI công nhận.

- Được tải, sử dụng và chia sẻ miễn phí **bản gốc, không chỉnh sửa**.
- Cấm bán lại, thu phí tải xuống/truy cập hoặc đưa UMCP vào gói trả phí để bán quyền truy cập.
- Không được sửa đổi, đổi tên, tạo bản phái sinh hoặc phát hành bản đã sửa nếu chưa có chấp thuận trước bằng văn bản của **King Cat Uia**.
- Khi chia sẻ bản gốc, phải giữ nguyên tên dự án, tên tác giả, thông báo bản quyền và giấy phép.

Đọc đầy đủ: [LICENSE](LICENSE).
