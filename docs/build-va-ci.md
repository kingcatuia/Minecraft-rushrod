# Build, kiểm thử và CI

> **Tình trạng thật:** dự án **chưa từng được build bằng Maven** và **chưa có file JAR nào**. Nơi mã nguồn được viết
> không tải được Maven Central (`repo.maven.apache.org`) lẫn kho của Paper (`repo.papermc.io`) — máy chủ proxy của môi
> trường đó từ chối cả hai (HTTP 403, kiểm tra lại lần cuối ngày 20-12-2026). Vì vậy không có `paper-api` thật để biên
> dịch, và không có server Paper thật để chạy thử. Mọi con số kiểm thử trong tài liệu này và trong
> [báo cáo kiểm thử](bao-cao-kiem-thu.md) đến từ lõi (`umcp-core`) biên dịch bằng `javac` thường, **không** phải từ Maven
> và **không** phải từ Paper. File JAR sẽ có ngay khi chạy được lệnh build ở mục 2 trên một máy có Internet bình thường
> (hoặc bằng workflow ở mục 5).

## 1. Cần gì

| Thứ | Phiên bản | Ghi chú |
|---|---|---|
| JDK | 21 | `maven.compiler.release` = 21. Paper 1.21.x chạy trên Java 21. |
| Maven | 3.9 trở lên | `mvn -v` để xem. |
| Internet tới | `repo.maven.apache.org`, `repo.papermc.io` | kho Paper khai báo trong `umcp-paper/pom.xml`. |

Mã được biên dịch với `paper-api` **1.21.11-R0.1-SNAPSHOT**; `plugin.yml` khai báo `api-version: '1.21'`.

## 2. Build ra file JAR

```bash
mvn -B -ntp package
```

Kết quả: `umcp-paper/target/UniversalMinecraftMCP.jar` (tên **không** kèm số phiên bản — theo quy ước của bạn). JAR chỉ
đóng gói thêm `umcp-core` (shade); `paper-api` là `provided`, không nằm trong JAR.

Kiểm tra nhanh JAR có đúng thứ cần có:

```bash
unzip -l umcp-paper/target/UniversalMinecraftMCP.jar | grep -E "plugin.yml|config.yml|UmcpPlugin.class|UmcpCore.class"
sha256sum umcp-paper/target/UniversalMinecraftMCP.jar
```

Phải thấy `plugin.yml`, `config.yml`, `vn/uiacat/umcp/paper/UmcpPlugin.class` và `vn/uiacat/umcp/core/UmcpCore.class`.
Nếu thấy thư mục `org/bukkit/` hay `io/papermc/` trong JAR thì cấu hình shade đang sai.

Chỉ chạy test, không đóng gói: `mvn -B -ntp test`. Chỉ lõi: `mvn -B -ntp -pl umcp-core test`.

## 3. Test tự động (không cần server Minecraft)

| Bộ test | Cách chạy | Đã chạy chưa |
|---|---|---|
| Test đơn vị lõi (194 test) | `mvn -B -ntp -pl umcp-core test` | Đã chạy **bằng `javac` + JUnit**: 194 OK (lần chạy lại gần nhất: 19-12-2026). **Chưa chạy bằng Maven/Surefire.** |
| Test phần Paper thuần (122 test) | `mvn -B -ntp -pl umcp-paper test` | Đã chạy bằng `javac` + JUnit, 122 OK. Các test này **không** nạp `paper-api`. **Chưa chạy bằng Maven.** |
| End-to-end với SDK Python chính thức | `bash scripts/e2e/run-e2e.sh` (cần `pip install mcp`) | Đã chạy: 76/76 |
| End-to-end với SDK TypeScript chính thức | `scripts/e2e/e2e_node_sdk.mjs` (xem đầu file) | Đã chạy: 47/47 |

Phạm vi của hai bộ E2E: gateway thật chạy trong một tiến trình Java riêng, nói chuyện qua HTTP thật với SDK chính thức;
nhưng công cụ là các `test_*` và "luồng chính của game" là một thread giả. **Đây không phải là Paper** và không nói gì
về ChatGPT, Claude hay Gemini.

## 4. Kiểm thử trên server Paper thật

Script `scripts/e2e/e2e_paper_server.py` tải/khởi động một server Paper thật, nạp JAR, rồi chạy 16 mục kiểm thử của đặc tả
(S01-S16) qua HTTP thật. Nó **chưa từng chạy với Paper thật** (xem đầu file script); phần máy khách HTTP/MCP của nó đã được
thử với gateway ở mục 3 (31/31 kiểm tra), phần điều khiển server Paper thì chưa.

```bash
pip install mcp pyyaml
python3 scripts/e2e/e2e_paper_server.py \
  --plugin-jar umcp-paper/target/UniversalMinecraftMCP.jar \
  --paper-version 1.21.11 --contact https://github.com/<bạn>/<repo> \
  --workdir /tmp/umcp-paper-run --accept-eula --report paper-report.json
```

- **`--accept-eula` nghĩa là chính bạn đồng ý EULA của Minecraft** (<https://aka.ms/MinecraftEULA>). Script không bao giờ
  tự đồng ý thay bạn; thiếu cờ này nó dừng ngay.
- Cần JDK đúng với phiên bản Paper: 21 cho 1.21.x, 25 cho 26.x.
- `--paper-jar <file>` dùng một file Paper có sẵn thay cho `--paper-version`.
- `--check-empty-pause` thêm bước thử `pause-when-empty-seconds=10` (xem mục 6).
- Thư mục `--workdir` phải chưa tồn tại hoặc trống. Server chỉ nghe ở `127.0.0.1`.
- Token không bao giờ được in ra; log của script đã che token và endpoint.

Script chạy 5 giai đoạn (một tiến trình Paper, khởi động lại một lần): khởi động với `config.yml` mẫu → sửa cấu hình +
`/umcp restart` + nhiều client + regenerate/revoke ngay trên server đang chạy → dừng/khởi động lại cả server (đổi cổng) →
luồng phê duyệt của một tool ghi, tải đồng thời trong khi hỏi console, quét log tìm token bị lộ → (tùy chọn) pause-when-empty.
Bảng kiểm tra chi tiết nằm trong [báo cáo kiểm thử](bao-cao-kiem-thu.md).

Chat trong game (`@ai`) **không** nằm trong script này vì cần một client Minecraft đăng nhập thật; xem danh sách kiểm thử
thủ công trong báo cáo.

## 5. GitHub Actions

File `.github/workflows/build.yml` (chưa chạy lần nào — chỉ kiểm tra được cú pháp YAML):

| Job | Khi nào chạy | Làm gì |
|---|---|---|
| `build` | mỗi lần push / pull request | `mvn -B -ntp package` (kèm test đơn vị), in nội dung JAR, đưa JAR + sha256 lên mục Artifacts, chạy E2E với SDK Python và TypeScript chính thức trên chính các lớp Maven vừa build |
| `paper-test` | **chạy tay** (Actions → *Build and test* → *Run workflow*), phải đánh dấu `run_paper_test` **và** `accept_eula` | tải Paper, chạy `e2e_paper_server.py`, đưa báo cáo + log (không có token) lên Artifacts |
| `paper-26-compile` | chạy tay, đánh dấu `compile_for_paper_26` | thử biên dịch với API Paper 26.x (profile `paper-26`, JDK 25) |

Các bước: tạo một repo GitHub trống cho dự án này, đẩy mã nguồn lên, mở tab **Actions**. JAR xuất hiện ở mục *Artifacts* của lần
chạy `build` thành công. **Đừng dùng repo của dự án khác** (ví dụ `tysc`) — dự án này không liên quan tới chúng.

Hộp `accept_eula` là một lựa chọn có chủ đích: workflow dừng với lỗi nếu bạn chạy `paper-test` mà không đánh dấu nó.

## 6. Những điều chưa biết (cần thử trên Paper thật)

- Biên dịch với `paper-api` thật: **chưa**. Mã Paper chỉ mới biên dịch thử với các lớp giả tự viết (chỉ để bắt lỗi cú
  pháp, không chứng minh khớp API thật).
- Paper 26.x: profile `-P paper-26` (đặt `paper.api.version` là `[26.3.build,)`, cần JDK 25 để chạy Maven) **chưa thử**.
  `plugin.yml` khai báo `api-version: '1.21'`; chưa biết Paper 26.x có nạp được không.
- `pause-when-empty-seconds`: tài liệu Paper nói tính năng này **tắt theo mặc định** vì "không tương thích với những gì
  plugin mong đợi khi không có người chơi". Nếu admin bật nó, chưa biết tool có còn chạy được khi server trống người —
  `--check-empty-pause` sinh ra để trả lời câu hỏi này. Cho đến khi có kết quả, đừng bật tính năng đó.
- Script `e2e_paper_server.py` và workflow: viết rồi, chưa chạy với Paper/GitHub thật; lần chạy đầu có thể cần sửa.
