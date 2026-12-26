# Build, kiểm thử và CI

> **Tình trạng thật (26-12-2026):** dự án **đã build thành công bằng Maven trên GitHub Actions** (repo
> `kingcatuia/Minecraft-rushrod`). Lần build biên dịch với `paper-api` thật, chạy 196 test lõi + 132 test phần Paper bằng
> Surefire, tạo `UniversalMinecraftMCP.jar` (khoảng 418 KB), rồi chạy hai bộ E2E bằng SDK MCP chính thức (Python 76/76,
> TypeScript 47/47).
>
> JAR đó **đã được nạp vào một server Paper 1.21.11 thật** (job `paper-test`, lần chạy gần nhất 51881065351, 26-12): 16 mục kiểm thử của
> đặc tả đều đạt, 154 kiểm tra, 0 lỗi, gồm thi hành thật `run_command`; thêm 6 kiểm tra phụ khi server tạm dừng. Cùng lần chạy đó, job `paper-chat-test` chạy **11 trong 12 mục
> của AI Chat** trên Paper thật với client Minecraft do script điều khiển và một nhà cung cấp AI **giả lập**: 172 kiểm tra,
> 0 lỗi (gồm cả 18 công cụ Minecraft mà AI Chat được phép dùng). **Nhưng** mục 5 (AI thật trả lời) **chưa chạy**, chưa có người chơi thật nào vào server trong các lần thử, và chưa thử
> Paper 26.x. Build xanh không chứng minh những phần đó. Xem [báo cáo kiểm thử](bao-cao-kiem-thu.md).
>
> Môi trường nơi mã nguồn được viết vẫn không tải được Maven Central (`repo.maven.apache.org`) và kho của Paper
> (`repo.papermc.io`): proxy ở đó trả HTTP 403 (kiểm tra lại ngày 20-12-2026). Vì vậy việc build chạy trên GitHub, và
> JAR lấy từ mục *Artifacts* của lần chạy (xem mục 5) hoặc tự build bằng lệnh ở mục 2.

## 1. Cần gì

| Thứ | Phiên bản | Ghi chú |
|---|---|---|
| JDK | 21 | `maven.compiler.release` = 21. Paper 1.21.x chạy trên Java 21. |
| Maven | 3.9 trở lên | `mvn -v` để xem. |
| Internet tới | `repo.maven.apache.org`, `repo.papermc.io` | kho Paper khai báo trong `umcp-paper/pom.xml`. |

Mã được biên dịch với `paper-api` **1.21.11-R0.1-SNAPSHOT** (bản SNAPSHOT: nội dung có thể đổi theo thời gian, nên kết quả
biên dịch ở một ngày khác có thể khác); `plugin.yml` khai báo `api-version: '1.21'`.

## 2. Build ra file JAR

```bash
mvn -B -ntp package
```

Kết quả: `umcp-paper/target/UniversalMinecraftMCP.jar` (tên **không** kèm số phiên bản — theo quy ước của bạn). JAR chỉ
đóng gói thêm `umcp-core` (shade); `paper-api` là `provided`, không nằm trong JAR.

Kiểm tra JAR có đúng thứ cần có (script chỉ dùng thư viện chuẩn của Python, in `[PASS]`/`[FAIL]` từng mục):

```bash
python3 scripts/ci/inspect_jar.py umcp-paper/target/UniversalMinecraftMCP.jar \
  --config umcp-paper/src/main/resources/config.yml
sha256sum umcp-paper/target/UniversalMinecraftMCP.jar
```

Nó kiểm tra: file ZIP hợp lệ; có `plugin.yml`, `config.yml`, `UmcpPlugin` và `UmcpCore`; **không** có lớp của server
(`org/bukkit/`, `io/papermc/`...) hay thư viện/lớp hỗ trợ test; mọi lớp đều Java 21 trở xuống; `plugin.yml` đã được Maven
điền version và `main` trỏ tới lớp có thật; `config.yml` trong JAR giống hệt file trong mã nguồn. Script **không** chạy
plugin — nó chỉ nhìn vào bên trong file.

Chỉ chạy test, không đóng gói: `mvn -B -ntp test`. Chỉ lõi: `mvn -B -ntp -pl umcp-core test`.

## 3. Test tự động (không cần server Minecraft)

| Bộ test | Cách chạy | Đã chạy chưa |
|---|---|---|
| Test đơn vị lõi (194 test) | `mvn -B -ntp -pl umcp-core test` | **Có**: Maven/Surefire trên GitHub Actions, 194 OK (20-12-2026); trước đó cũng chạy cục bộ bằng `javac` + JUnit. |
| Test phần Paper thuần (122 test) | `mvn -B -ntp -pl umcp-paper test` | **Có**: Maven/Surefire trên GitHub Actions, 122 OK. Các test này **không** nạp server Paper; chúng chỉ kiểm tra phần logic không gọi Bukkit. |
| End-to-end với SDK Python chính thức | `bash scripts/e2e/run-e2e.sh` (cần `pip install mcp`) | **Có**: 76/76 trên GitHub Actions và cục bộ |
| End-to-end với SDK TypeScript chính thức | `scripts/e2e/e2e_node_sdk.mjs` (xem đầu file) | **Có**: 47/47 trên GitHub Actions và cục bộ |

Phạm vi của hai bộ E2E: gateway thật chạy trong một tiến trình Java riêng, nói chuyện qua HTTP thật với SDK chính thức;
nhưng công cụ là các `test_*` và "luồng chính của game" là một thread giả. **Đây không phải là Paper** và không nói gì
về ChatGPT, Claude hay Gemini.

## 4. Kiểm thử trên server Paper thật

Script `scripts/e2e/e2e_paper_server.py` tải/khởi động một server Paper thật, nạp JAR, rồi chạy 16 mục kiểm thử của đặc tả
(S01-S16) qua HTTP thật và console thật. Nó đã chạy **năm lần** trên Paper 1.21.11 build 133 (GitHub Actions, từ 21 đến 26-12-2026), cả
năm lần đạt 16 mục (113, 143, 149, 160 rồi 160 kiểm tra; từ lần thứ ba gồm 6 kiểm tra phụ X01; 0 lỗi); trước đó phần máy khách HTTP/MCP của nó đã được thử với gateway ở mục 3 (31/31).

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

Chat trong game (`@ai`) **không** nằm trong script này vì cần client Minecraft đăng nhập thật; nó có script riêng ở mục 4.1.

### 4.1. Kiểm thử AI Chat trên Paper thật

Script `scripts/e2e/e2e_paper_ai_chat.py` chạy 12 mục kiểm thử AI Chat (T01-T12) trên một server Paper thật. Các "người chơi" là
client Minecraft thật do [mineflayer](https://github.com/PrismarineJS/mineflayer) điều khiển (`scripts/e2e/chat_bot.mjs`); họ gõ
`@ai ...` và lệnh `/umcp ...` vào chat. Nhà cung cấp AI là một **máy chủ HTTP giả lập** (`scripts/e2e/mock_ai_server.py`) nói đúng
bốn dạng yêu cầu của plugin. Nó đã chạy bảy lần trên Paper 1.21.11 build 133 (GitHub Actions, từ 22 đến 26-12-2026): lần gần nhất đạt
172/172 kiểm tra; mục T05 (AI thật trả lời) được báo là *NOT TESTED*, không đếm là đạt hay hỏng.

```bash
pip install pyyaml
mkdir -p /tmp/botclient && cd /tmp/botclient && npm init -y >/dev/null && npm install mineflayer@4.37.1 && cd -
python3 scripts/e2e/e2e_paper_ai_chat.py \
  --plugin-jar umcp-paper/target/UniversalMinecraftMCP.jar \
  --paper-version 1.21.11 --contact https://github.com/<bạn>/<repo> \
  --workdir /tmp/umcp-chat-run --mineflayer-dir /tmp/botclient/node_modules/mineflayer \
  --accept-eula --report chat-report.json
```

- Cần **Node 22 trở lên** (mineflayer 4.37.1) và JDK đúng với phiên bản Paper, giống mục 4.
- **`--accept-eula` nghĩa là chính bạn đồng ý EULA của Minecraft**, như ở script trên; thiếu cờ này nó dừng ngay.
- Máy chủ giả và server chỉ nghe ở `127.0.0.1`. Khóa API của máy chủ giả là một chuỗi ngẫu nhiên do script sinh ra cho mỗi lần chạy,
  không phải khóa của bạn; **script không gọi dịch vụ AI thật và không cần khóa API nào của bạn**.
- Script chia làm ba giai đoạn (A chính; B đổi nhà cung cấp bằng lệnh + `umcp restart` + `allowed-groups` + hết thời gian; C khởi
  động lại cả server + nhóm `console` + người chơi thường có `umcp.chat.use`). Mô tả và bảng kết quả: báo cáo kiểm thử, mục 2.4, 4, 6.1.
- Bí mật (token MCP, endpoint id, khóa API của máy chủ giả) không bao giờ được in; bước cuối quét mọi tin nhắn của người chơi,
  thân yêu cầu gửi cho nhà cung cấp, log console, `audit.log` và `config.yml` để tìm chúng.

## 5. GitHub Actions

File `.github/workflows/build.yml`:

| Job | Khi nào chạy | Làm gì | Đã chạy chưa |
|---|---|---|---|
| `build` | mỗi lần push vào `main`/`master` và mỗi pull request | `mvn -B -ntp package` (kèm test đơn vị), kiểm tra bên trong JAR (`scripts/ci/inspect_jar.py`), đưa JAR + sha256 lên mục Artifacts, chạy E2E với SDK Python và TypeScript chính thức trên chính các lớp Maven vừa build | **Có**, xanh (20-12-2026) |
| `paper-test` | **chạy tay** (Actions → *Build and test* → *Run workflow*), phải đánh dấu `run_paper_test` **và** `accept_eula` | tải Paper, chạy `e2e_paper_server.py`, in log server (đã che token) vào log của job và bảng kết quả S01-S16 vào trang tóm tắt của lần chạy, đưa báo cáo + log lên Artifacts | **Có**, xanh (24-12-2026, Paper 1.21.11: 16/16 mục, 143 kiểm tra + 6 kiểm tra phụ X01) |
| `paper-chat-test` | **chạy tay**, phải đánh dấu `run_chat_test` **và** `accept_eula` | tải Paper, cài mineflayer, chạy `e2e_paper_ai_chat.py` (T01-T12 với máy chủ AI giả lập), in log server (đã che bí mật) vào log của job và bảng kết quả vào trang tóm tắt, đưa báo cáo + log đã che lên Artifacts `paper-chat-test-logs` | **Có**, xanh (23-12-2026, Paper 1.21.11: 171 kiểm tra, 0 lỗi; mục T05 chưa chạy). Lần đầu của mỗi đợt có kiểm tra đỏ (sai sót của script; và một lỗi nhỏ thật của plugin ở `broadcast_message`), đã sửa |
| `paper-26-compile` | chạy tay, đánh dấu `compile_for_paper_26` | biên dịch + chạy test đơn vị + kiểm tra JAR với API Paper 26.x (profile `paper-26`, JDK 25) và in phiên bản `paper-api` đã được chọn | **Có**, xanh (20-12-2026) |

**Lấy file JAR:** Actions → chọn một lần chạy `build` đã xanh → cuối trang, mục *Artifacts* → `UniversalMinecraftMCP-jar` (gồm
`UniversalMinecraftMCP.jar` và file `.sha256`). Artifact được GitHub giữ có thời hạn (thường là 90 ngày, chỉnh được trong cài đặt repo). Trang tóm tắt của lần
chạy cũng có bảng kết quả kiểm tra JAR.

**Chạy kiểm thử trên Paper thật:** Actions → *Build and test* → *Run workflow* → đánh dấu `run_paper_test` và `accept_eula`
(chỉ khi bạn đã đọc và đồng ý EULA của Minecraft) → *Run workflow*. Xem kết quả ở trang tóm tắt của lần chạy và ở log của bước
*Show the server log and the failed checks*.

**Chạy kiểm thử AI Chat trên Paper thật:** cũng là *Run workflow*, nhưng đánh dấu `run_chat_test` và `accept_eula`. Kết quả ở
trang tóm tắt và ở log của bước *Show the server log and the failed checks*.

Hộp `accept_eula` là một lựa chọn có chủ đích: workflow dừng với lỗi nếu bạn chạy `paper-test` hay `paper-chat-test` mà không đánh dấu nó.

Lưu ý khi đọc log hoặc artifact từ công cụ tự động: nhiều môi trường sandbox không cho tải file artifact (chúng nằm ở một
máy chủ lưu trữ riêng), nhưng đọc được log của job. Vì thế mọi kết quả quan trọng đều được in ra log.

## 6. Những điều chưa biết (cần thử trên Paper thật)

- Biên dịch với `paper-api` thật: **đã biên dịch được** (1.21.11-R0.1-SNAPSHOT, 20-12-2026). Điều này chỉ nói rằng chữ ký các
  hàm Bukkit/Paper mà mã gọi tồn tại; nó không nói rằng chúng hoạt động đúng khi chạy.
- Paper 26.x: profile `-P paper-26` (đặt `paper.api.version` là `[26.3.build,)`, cần JDK 25 để chạy Maven) **biên dịch được**
  (20-12-2026): khoảng phiên bản đó được Maven chọn thành `paper-api` **26.4.1.build.77-alpha** (tên có hậu tố `-alpha`),
  194 + 122 test đơn vị xanh (số test lúc đó), JAR đạt 16/16 kiểm tra nội dung (bytecode vẫn là Java 21). **Nạp và chạy trên server Paper 26.x:
  chưa thử.** `plugin.yml` khai báo `api-version: '1.21'`; chưa biết server 26.x có nạp được JAR này không.
- `pause-when-empty-seconds`: **đã thử** (24-12-2026, run 51563445538, Paper 1.21.11, bước `--check-empty-pause`). Paper
  tự ghi mặc định `-1` (tắt). Đặt thành 10 thì server tạm dừng thật khi không ai online, và MCP vẫn đọc (`server_info`,
  `get_block`) và ghi (`set_time` đã duyệt) được. Các công cụ khác chưa thử ở trạng thái này.
- Script `e2e_paper_server.py`: đã chạy năm lần trên Paper thật (từ 21 đến 26-12-2026), cả năm lần đạt. Nó chạy không giao diện, chế độ offline, thế giới
  phẳng, **không có người chơi**; vì vậy chưa kiểm tra: gợi ý Tab, LuckPerms, TLS và reverse proxy, Paper 26.x. Một lần chạy
  xanh trên một runner của GitHub chưa nói gì về máy của bạn.
- Script `e2e_paper_ai_chat.py`: đã chạy bảy lần trên Paper thật (lần gần nhất 172/172), với client Minecraft do script điều khiển
  và nhà cung cấp AI giả lập. Nó đã kiểm tra lệnh `/umcp` do người chơi gõ, quyền Bukkit (OP, người chơi thường, `permissions.yml`),
  bộ lắng nghe chat `@ai` và 18 công cụ Minecraft (mọi công cụ AI Chat được phép dùng). Chưa kiểm tra: **một dịch vụ AI thật trả lời** (T05), LuckPerms, plugin chat
  khác cùng lắng nghe chat, client chính thức và chat có chữ ký. (`run_command` không bao giờ đưa
  cho AI Chat; nó được chạy thật bằng `e2e_paper_server.py`.)
