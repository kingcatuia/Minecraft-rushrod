# Báo cáo kiểm thử

Universal Minecraft MCP Connector · tác giả **King Cat Uia** · cập nhật 26-12-2026

## 0. Đọc trước: dự án CHƯA được đánh dấu hoàn thành (còn đúng một mục bắt buộc)

Chính bạn đã yêu cầu: *"Không đánh dấu hoàn thành chỉ dựa trên kiểm thử tĩnh"*, *"Không đánh dấu hoàn thành nếu chưa
build thành công"*, *"Không tuyên bố hoàn thành nếu chưa kiểm thử trên Paper Server thật"*. Plugin nay **đã build, đã chạy
trên server Paper thật cho cả 16 mục của đặc tả (mục 2.3) và cho AI Chat (11 trên 12 mục, mục 2.4)**. Còn **một mục bắt
buộc chưa chạy: mục 5 của AI Chat, "AI thật trả lời"**: nó cần một dịch vụ AI thật và khóa API của chính bạn, thứ mà môi
trường kiểm thử không có (và tôi không xin khóa của bạn). Vì vậy dự án **chưa được đánh dấu hoàn thành**:

| Việc | Tình trạng |
|---|---|
| Mã nguồn Java (lõi `umcp-core` + adapter `umcp-paper`) | Đã viết đủ. |
| Build bằng Maven ra `UniversalMinecraftMCP.jar` | **Đã build thành công trên GitHub Actions (20-12-2026 và các lần sau):** `mvn -B -ntp package` xanh, JAR khoảng 418 KB (mục 2.1). Nơi viết mã không tải được `repo.maven.apache.org` và `repo.papermc.io` (proxy trả HTTP 403), nên JAR lấy từ mục *Artifacts* của lần chạy trên GitHub. |
| Chạy plugin trên server Paper thật | **Đã chạy** trên Paper **1.21.11 build 133** (Temurin 21.0.13, GitHub Actions): plugin nạp được, phục vụ MCP, tắt và bật lại sạch (mục 2.3), và nhận chat của người chơi (mục 2.4). Giới hạn: máy chủ chạy không giao diện, chế độ offline, thế giới phẳng; "người chơi" ở mục 2.4 là **client Minecraft thật do script điều khiển** (mineflayer), không phải người; chưa thử Paper 26.x. |
| 16 mục kiểm thử thực tế (mục 10 của đặc tả) | **16/16 đạt trên Paper 1.21.11** (154 kiểm tra, thêm 6 kiểm tra phụ X01; 0 lỗi; mục 2.3 và 3). Các giới hạn nằm ngay trong từng mục. |
| 12 mục kiểm thử AI Chat (mục 13 của đặc tả) | **11/12 đạt trên Paper 1.21.11** (172 kiểm tra, 0 lỗi, gồm cả việc chạy thật 18 công cụ Minecraft mà AI Chat được phép dùng; mục 2.4 và 4). **Mục 5 (AI thật trả lời) chưa chạy.** Các mục còn lại dùng **AI giả lập**: một máy chủ HTTP của chúng tôi nói đúng bốn dạng yêu cầu mà plugin hỗ trợ; nó chứng minh đường truyền chứ không chứng minh dịch vụ AI thật chấp nhận yêu cầu. |
| Tương thích ChatGPT / Claude / Gemini | **Không tuyên bố.** Dạng yêu cầu của OpenAI, Anthropic, Gemini viết theo tài liệu chính thức và chạy được với AI giả lập; chưa lần nào gọi dịch vụ thật. Hướng dẫn kết nối dựa trên tài liệu chính thức đã đọc, chưa thử thật. |

Các kết quả ở mục 2.1 và 2.2 là của **kiểm thử mô phỏng**: chúng cho thấy logic của lõi đúng với những gì test kiểm tra,
nhưng không tự chứng minh plugin chạy được trên Paper. Bằng chứng chạy trên Paper nằm riêng ở mục 2.3.

## 1. Thuật ngữ: "mô phỏng" nghĩa là gì

- **Lõi thật:** mã `umcp-core` thật (HTTP, xác thực, credentials, phiên, giao thức MCP, vòng lặp AI Chat) chạy trên JDK 21.
- **Luồng chính giả:** thay cho thread chính của Minecraft là một thread tự viết (`TestSupport.FakeMainThread`).
- **Tool thử:** `test_echo`, `test_write`, `test_slow`... thay cho các tool Minecraft thật (`server_info`, `get_block`...).
  Không có dữ liệu Minecraft nào được giả lập trong plugin; trong test, dữ liệu do tool thử tự trả.
- **AI giả lập:** nhà cung cấp AI là kịch bản có sẵn hoặc máy chủ HTTP giả; không có lần gọi dịch vụ AI thật nào.
- **SDK chính thức:** SDK MCP của Python và TypeScript làm máy khách nói chuyện HTTP thật với gateway thật chạy ở một tiến
  trình Java riêng. Đó là hai bản cài đặt máy khách độc lập, **không phải** các nền tảng AI khác nhau.

Môi trường chạy: JDK 21 (`javac --release 21 -Xlint:all`), JUnit 4.13.2, Python 3.13.18 + `mcp` 2.3.0 + `httpx2` 2.13.1,
Node 22.23.5 + `@modelcontextprotocol/sdk` 1.32.2: đó là môi trường **cục bộ** (mục 2.2), **không** dùng Maven vì không tải
được kho. Trên GitHub Actions (mục 2.1): Ubuntu, Temurin 21, Maven + Surefire 3.5.2, Python 3.13.18 + `mcp` 2.3.0, Node 22 +
`@modelcontextprotocol/sdk` 1.32.2.

## 2. Kết quả

### 2.1. Trên GitHub Actions bằng Maven (20-12-2026; ba lần chạy đầu đều xanh)

| Bước | Kết quả |
|---|---|
| `mvn -B -ntp package` | **BUILD SUCCESS** (47,6 giây). `umcp-core`: 75 file nguồn + 13 file test; `umcp-paper`: 26 file nguồn + 11 file test, biên dịch `release 21` với `paper-api` 1.21.11-R0.1-SNAPSHOT thật |
| Test đơn vị lõi (Surefire) | **194 OK**, 0 lỗi, 0 bỏ qua, đủ 10 lớp |
| Test phần Paper (Surefire) | **122 OK**, 0 lỗi, 0 bỏ qua, đủ 10 lớp. Không lớp hỗ trợ nào (`TestSupport`, `HarnessMain`, `MiniYaml`) bị chạy nhầm thành test |
| JAR | `umcp-paper/target/UniversalMinecraftMCP.jar`, 414 144 byte, 190 tệp (183 lớp, toàn bộ bytecode Java 21). `scripts/ci/inspect_jar.py` (lần chạy thứ ba, commit `415997b`): **16/16 kiểm tra đạt** — ZIP hợp lệ; có `plugin.yml`, `config.yml`, `UmcpPlugin`, `UmcpCore`; không đóng gói lớp của server (`org.bukkit`, `io.papermc`...) hay lớp/thư viện test; `plugin.yml` đã được điền version `1.0.0` và `main` trỏ tới lớp có thật; `config.yml` trong JAR giống hệt bản nguồn |
| E2E với SDK Python chính thức | **76/76** |
| E2E với SDK TypeScript chính thức | **47/47** |

Số test trùng khớp với lần chạy cục bộ bằng `javac` + JUnit (mục 2.2), tức là Maven chạy đúng cùng những test đó. Mỗi lần
build cho JAR cùng kích thước nhưng **sha256 khác nhau** (dấu thời gian trong file ZIP): hãy dùng sha256 của chính file bạn
tải, ghi trong file `.sha256` cạnh nó. Lưu ý như mọi chỗ khác: đây vẫn là kiểm thử mô phỏng, không phải Paper; "JAR đạt 16/16"
chỉ nói về nội dung file, không nói plugin chạy được.

Lần build gần nhất (26-12-2026, run 51881065351): lõi **196 OK**, phần Paper **132 OK** (thêm `PaperToolsTest`), JAR
418 044 byte, 16/16 kiểm tra nội dung JAR đạt.

### 2.2. Cục bộ bằng `javac` + JUnit (19-12-2026, 17:15-17:17 giờ Việt Nam)

| Bộ kiểm thử | Kết quả | Phạm vi |
|---|---|---|
| Biên dịch lõi `-Xlint:all` | 0 cảnh báo, thoát 0 | Chỉ `umcp-core` (Java thuần). |
| Test đơn vị lõi | **194 OK** | 10 lớp: AI Chat (`ChatUnitTests` 57, `ChatServiceTest` 37, `ProviderWireTest` 28), gateway (`GatewayAuthTest` 15, `RotationTest` 12, `UnitTests` 12, `PersistenceTest` 10, `ProtocolTest` 9, `ApprovalTest` 9, `ConcurrencyTest` 5). |
| Test phần Paper thuần | **122 OK** | 10 lớp, **không nạp `paper-api`**: logic công cụ (`ToolLogicTest` 32), logic adapter (`AdapterLogicTest` 23), cấu hình (`ConfigCheckTest` 11, `ConfigFileTest` 11), `PaperPureTest` 11, `AtomicWriteTest` 10, `GameThreadTest` 8, `MiniYamlTest` 8, `FmtTest` 6, `ThrottleTest` 2. |
| E2E với SDK Python chính thức | **76/76** | Streamable HTTP (8), luồng phê duyệt (6), kỷ nguyên không trạng thái 2026-07-28 (4 + 4), SSE cũ (3), xác thực (6), nhiều client (2), regenerate (15), regenerate chỉ token cắt phiên (10), regenerate token/revoke/restart (8), chế độ `endpoint-secret` (10). |
| E2E với SDK TypeScript chính thức | **47/47** | Streamable HTTP (8), SSE (8), xác thực (6), nhiều client (2), regenerate all (10), regenerate token (10), restart (3). |
| Phần máy khách của script Paper thật, với gateway thật | **31/31** | Xem mục 6. |
| Kiểm thử đột biến (mutation) | **124/124 bị bắt**, 0 sống sót | Sửa cố ý bản sao của mã/config rồi chạy test: lõi 31, phần Paper thuần 65, `config.yml` mẫu 28 (mục 5). |

Báo cáo JSON của hai bộ E2E ghi sẵn phạm vi: *"... against the real gateway with test_* tools and a stand-in main thread;
NOT a Paper server test; no AI platform was involved"*. Một dòng log `Session termination failed: 404` xuất hiện trong lúc
chạy E2E Python là bình thường: SDK cố đóng một phiên mà gateway đã chủ động cắt sau regenerate.

### 2.3. Trên server Paper thật (21 đến 26-12-2026, GitHub Actions, job `paper-test`)

Năm lần chạy, cùng khởi chạy tay với `run_paper_test`, `accept_eula`, Paper `1.21.11`, Java 21, job `paper-test` đều **xanh**:
50698601232 (21-12, commit `31ad624`, 113 kiểm tra), 51513442140 (24-12, commit `339202f`, 143 kiểm tra, thêm phần thi
hành thật `run_command`), 51563445538 (24-12, commit `39d9674`, 149 kiểm tra: 143 như lần trước cộng 6 kiểm tra phụ X01
khi server tạm dừng), 51763788674 (25-12, commit `e921732`, 160 kiểm tra kể cả X01, sau hai sửa đổi ở cuối mục này) và
51881065351 (26-12, commit `7c86ae6`, 160 kiểm tra kể cả X01, khoảng 2 phút). Bảng và số liệu dưới đây là của lần mới
nhất. Bạn đã đồng ý EULA của Minecraft cho các lần chạy này (trả lời "Đồng ý, hãy chạy").

| Thứ | Giá trị |
|---|---|
| Server | Paper **1.21.11 build 133** (tải bằng API Fill của PaperMC, đã kiểm sha256), Temurin 21.0.13 |
| JAR | đúng file `UniversalMinecraftMCP.jar` do job `build` của **cùng lần chạy** tạo ra |
| Cách chạy | `scripts/e2e/e2e_paper_server.py`: Paper thật, console thật, HTTP thật tới plugin; SDK MCP Python chính thức làm một client |
| Kết quả | **S01-S16 đều đạt: 154 kiểm tra đạt, 0 lỗi** (S01 15, S02 9, S03 2, S04 1, S05 4, S06 60, S07 2, S08 7, S09 12, S10 8, S11 3, S12 6, S13 9, S14 8, S15 5, S16 3), thêm 6/6 kiểm tra phụ X01 (tổng 160) |
| Dòng `ERROR` của server | 4 dòng `No key layers in MapLike[{}]` do chính Minecraft in khi nạp thế giới phẳng mà script tạo (tạp âm của môi trường thử, không phải của plugin). Không có ngoại lệ hay cảnh báo nào của plugin, ngoài cảnh báo khóa địa chỉ do bài "token sai" cố ý gây ra. |

Những điều lần chạy này đã chứng minh (đều đối chiếu với **chính server**, không với bản giả):

- `server_info` trả Paper `1.21.11-133-55000b1`, khớp dòng log khởi động; `list_players` khớp lệnh `list` của server;
  `get_block` ở đáy thế giới ra `minecraft:bedrock` và khớp `execute if block` của server.
- Tham số sai, tool lạ, tool của nhóm đang tắt, người chơi không online: đều là lỗi tool, server vẫn trả lời; `run_command` bị từ chối khi nhóm `console` đang tắt.
- Xác thực: không/sai/cắt ngắn token → 401 kèm `WWW-Authenticate`; endpoint sai → 404; token trong query string không được nhận;
  sai liên tục thì khóa địa chỉ (429) mà client khác không bị ảnh hưởng.
- Regenerate `all`/`token`/`endpoint` và `revoke all` qua console: credentials cũ bị từ chối (kể cả trộn cũ-mới), luồng SSE
  đang mở bị server đóng, **session ID cũ chết dù gửi kèm credentials mới hợp lệ**, `umcp sessions` không còn client cũ,
  `credentials.json` không chứa token nào.
- `umcp restart` giữ nguyên credentials và cắt phiên cũ. Dừng hẳn Paper (mã thoát 0, plugin `Disabling`, cổng đóng), đổi
  `server.port` sang 44529 rồi khởi động lại: cùng token + endpoint dùng được, credentials nạp từ đĩa, 4 bộ credentials cũ vẫn chết.
- Luồng phê duyệt của gateway ngoài với `set_time`: lần gọi đầu không chạy, `umcp pending` liệt kê, `umcp confirm`, chạy đúng
  một lần, và `time query daytime` của server khớp.
- **`run_command` được thi hành thật** (bật nhóm `console`; danh sách cho phép là `say, me, time set, setblock, stop, op,
  return`, ba mục cuối cố ý đưa vào để chứng minh danh sách cấm cứng vẫn thắng). Lệnh được phép phải được duyệt: trước khi
  duyệt thì không chạy; sau `/umcp confirm`, console server hiện `[Server] e2e-run-approved` đúng **một** lần; dùng lại mã
  thì bị từ chối; `/umcp deny` thì không chạy. Lời gọi không bao giờ được phép thì **bị từ chối ngay, không tạo yêu cầu
  duyệt**: `weather thunder`, `time add 5000` (ngoài danh sách), `stop`, `minecraft:stop`, `op E2eMallory`,
  `umcp regenerate all confirm`, `return run stop`, `setblock ... command_block`, một lệnh hai dòng; cả `set_block`,
  `fill_blocks`, `give_item` với command block, `fill_blocks` quá giới hạn và `set_time` ngoài khoảng. `/umcp pending`
  chỉ còn yêu cầu hợp lệ đang chờ và admin không nhận thông báo nào cho các lời gọi bị từ chối; server vẫn chạy, thời
  tiết, `credentials.json` và `ops.json` không đổi. Trên chính server, `return run say ...` thật sự chạy được lệnh bên
  trong, nên `return` nằm trong danh sách cấm cứng. Với `capture-output: true`, `time set 6000` trả về
  `Set the time to 6000` và `time query daytime` của server khớp; `say` và `me` vẫn mang tên `Server` (`[Server] ...`,
  `* Server ...`). `audit.log` ghi đủ 22 lời gọi `run_command`, trong đó đúng 4 lần `ok`.
- Hai hành vi lộ ra ở lần chạy 24-12 **đã được sửa ngày 25-12** theo yêu cầu của bạn và kiểm chứng từ run 51763788674:
  (1) trước đó danh sách cho phép và danh sách cấm chỉ được xét **sau** khi admin duyệt, nên `stop` vẫn xin phê duyệt rồi
  mới bị từ chối; nay lời gọi không bao giờ được phép bị từ chối ngay, không vào `/umcp pending`. Vá kèm vài kẽ hở liên
  quan: `return`, `schedule`, `debug`, `sudo` vào danh sách cấm cứng; ngoài các lệnh chat, `run_command` không được nêu
  tên command block hay block/item bị cấm, và không nhận chuỗi escape kiểu `\u`. (2) Khi `capture-output: true`, tin của
  `say` mang tên `[FeedbackForwardingSender]` (Paper đặt cố định cho loại người gửi dùng để lấy kết quả lệnh); nay các
  lệnh hiện tên người gửi (`say`, `me`, `msg`, `tell`, `w`, `teammsg`, `tm`) luôn chạy bằng console `Server`, đổi lại
  output của chúng không được thu về.
- 8 client song song mỗi client một phiên; 10 client × 20 lần gọi trong 1,1 giây: thành công 200, bận 0, lỗi 0; console luôn trả
  lời (3 lần hỏi, chậm nhất 0,22 giây); watchdog của Paper không kích hoạt; 0 cảnh báo `Can't keep up`; TPS 20,01 sau tải.
- Không token và không endpoint id nào xuất hiện trong console hay bất kỳ file log nào của cả lần chạy; `audit.log` ghi các
  thay đổi credentials.
- **Server trống người và bị tạm dừng** (X01, từ lần chạy thứ ba): Paper 1.21.11 tự ghi mặc định `pause-when-empty-seconds=-1`
  (tắt). Đặt thành 10 rồi khởi động lại, không ai vào: console in `Server empty for 10 seconds, pausing` và đồng hồ game đứng
  yên (`time query gametime` không đổi sau 5 giây). Trong lúc đó `server_info` và `get_block` vẫn trả dữ liệu thật, `set_time`
  được duyệt bằng `/umcp confirm` vẫn chạy (đồng hồ server hiện đúng 13000), và server vẫn đang tạm dừng sau đó. Chỉ ba công
  cụ này được thử ở trạng thái tạm dừng.

**Các lần chạy này KHÔNG chứng minh:** chưa có người chơi nào vào server (`online_players` luôn là 0, chế độ offline, thế giới
phẳng do script tạo; người chơi do script điều khiển chỉ có ở lần chạy AI Chat, mục 2.4); qua cổng ngoài chỉ nhóm `read`,
`set_time` và `run_command` được thi hành thành công (hai công cụ ghi đều qua phê duyệt), còn `set_block`, `fill_blocks`,
`give_item` ở cổng này mới thử phần từ chối; thi hành thật của các công cụ ghi khác (`set_weather`, `set_block`,
`fill_blocks`, nhóm `player` và `chat`) ở mục 2.4; quyền trong game (Bukkit permission, LuckPerms), gợi ý Tab, lệnh `/umcp` do người chơi gõ chưa (quyền và
lệnh của người chơi: mục 2.4); TLS tích hợp và reverse proxy thật chưa; mục 16 là 8 client thô + SDK chính thức chứ
**không** phải nhiều nền tảng AI; máy CI chậm hơn và trống hơn một server thật nên TPS 20 không nói gì về server đông
người; Paper 26.x chưa chạy; job này mới chạy năm lần, mỗi lần trên một máy CI mới.

### 2.4. Trên server Paper thật, AI Chat (22 đến 26-12-2026, GitHub Actions, job `paper-chat-test`)

Bảy lần chạy, đều khởi chạy tay với `run_chat_test`, `accept_eula` (bạn đã đồng ý EULA), Paper `1.21.11`, Java 21. Lần 1-2 (22-12-2026) chạy T01-T12. Lần 3-5 (23-12-2026) thêm phần mở rộng của T06/T07 cho các công cụ chưa ai chạy thật: `set_weather`, `set_gamemode`, `give_item`, `teleport_player`, `fill_blocks`, `broadcast_message`, `send_message`, `kick_player`, `list_plugins`, `get_player_info` (với người chơi thật đang online), rồi `get_highest_block` và `scan_area` (trước đó chỉ cổng ngoài đã chạy hai công cụ này). Lần 6-7 (25 và 26-12-2026) chạy lại toàn bộ sau các sửa đổi:

| Lần | Commit | Kết quả |
|---|---|---|
| 1 | `9443fd9` (run 51027080119) | **141/143.** Hai kiểm tra đỏ đều là **sai sót của script**, không phải lỗi plugin: (a) script kỳ vọng dòng "AI chat is off." khi AI chat tắt, trong khi plugin **cố ý** không đụng tới chat lúc tắt (`@ai` khi đó chỉ là chữ thường, xem javadoc của `ChatListener`); (b) bộ quét log báo nhầm các dòng WARN *bình thường* khi nhà cung cấp AI không kết nối được (chúng chứa tên lớp `ConnectException`). Lần này còn lộ ra một điểm nhỏ của plugin: mỗi yêu cầu AI thất bại ghi **hai** dòng WARN giống nhau. |
| 2 | `ad9a0a4` (run 51029317319) | **143/143 đạt, 0 lỗi, 0 bỏ qua**; phần kiểm thử chạy 4 phút 19 giây. Script đã sửa (a), (b); plugin chỉ còn ghi **một** dòng WARN cho mỗi yêu cầu thất bại. 141 kiểm tra chung của hai lần đều đạt cả hai lần. |
| 3 | `8f1316f` (run 51249434316) | **168/169.** Lần đầu của phần mở rộng. Một kiểm tra đỏ là **sai sót của script**: cờ `isRaining` của mineflayer ra ngược với thực tế (sai khi mức mưa phía client đã là 1, đúng sau khi mưa đã tạnh), nên kiểm tra "client của người chơi khác được báo trời mưa" đỏ, còn kiểm tra "trời tạnh" thì đạt **một cách rỗng** (cờ không bao giờ lên đúng). Lần này còn lộ ra một lỗi nhỏ **thật của plugin**: `broadcast_message` báo `delivered_to: 4` khi chỉ có 3 người chơi, vì `Server#broadcast` đếm cả console. |
| 4 | `2f6206c` (run 51251063293; plugin sửa ở `d041549`) | **169/169 đạt, 0 lỗi, 0 bỏ qua**; phần kiểm thử chạy 5 phút 11 giây. Script đọc **mức mưa/sấm** của client (thứ trò chơi dùng để vẽ thời tiết) thay vì cờ, và kiểm tra "trời tạnh" đòi cả hai mức về 0; `broadcast_message` nay báo đúng `delivered_to: 3` và script đòi đúng 3. |
| 5 | `cf07f2f` (run 51302147646) | **171/171 đạt, 0 lỗi, 0 bỏ qua**; phần kiểm thử chạy 5 phút 32 giây. Thêm hai kiểm tra: `get_highest_block` và `scan_area` được hỏi qua `@ai`; lời mô tả của các kiểm tra thời tiết sửa thành "trên 0,9" cho đúng với điều chúng kiểm. |
| 6 | `e921732` (run 51763788674) | **171/171 đạt, 0 lỗi**, sau khi sửa việc từ chối trước phê duyệt và tên người gửi của `say`. Log lộ ra một lỗi **thật có từ trước**: khi khóa AI lấy từ biến môi trường (cách được khuyến nghị), plugin cảnh báo nhầm dòng `api-key` trong `config.yml` là "không phải cài đặt của plugin (typo?)". |
| 7 | `7c86ae6` (run 51881065351) | **172/172 đạt, 0 lỗi, 0 bỏ qua**; phần kiểm thử chạy 5 phút 26 giây. Đã sửa cảnh báo nhầm đó (thêm một test đơn vị và một kiểm tra trên server thật: không dòng nào của `config.yml` bị báo là gõ sai). |

| Thứ | Giá trị |
|---|---|
| Server | Paper **1.21.11 build 133** (tải bằng API Fill của PaperMC, đã kiểm sha256), Temurin 21.0.13 |
| JAR | đúng file `UniversalMinecraftMCP.jar` do job `build` của **cùng lần chạy** tạo ra |
| Người chơi | 2 đến 7 client Minecraft 1.21.11 thật cùng lúc, do [mineflayer](https://github.com/PrismarineJS/mineflayer) 4.37.1 (Node 22) điều khiển, đăng nhập chế độ offline; họ **tự gõ** `@ai ...` và lệnh `/umcp ...` vào chat như người chơi (2 OP, 2 người chơi thường, 4 người chơi cho bài tải) |
| Nhà cung cấp AI | **AI giả lập** `scripts/e2e/mock_ai_server.py`: máy chủ HTTP nói đúng bốn dạng yêu cầu của plugin (OpenAI Chat Completions, OpenAI Responses, Anthropic Messages, Gemini generateContent), kiểm khóa API, ghi mọi yêu cầu, trả lời theo từ khóa (gọi công cụ, nhớ lại lịch sử, trả chậm, lỗi HTTP, cố ý nói ra bí mật, vòng lặp công cụ vô hạn) |
| Cách chạy | `scripts/e2e/e2e_paper_ai_chat.py` (ba giai đoạn: A chính, B `umcp restart` + `allowed-groups` + hết thời gian, C khởi động lại cả server + nhóm `console` bật + người chơi thường có `umcp.chat.use`) |
| Kết quả (lần 7) | T01 14 · T02 9 · T03 3 · T04 9 · **T05 chưa chạy** · T06 12 · T07 26 · T08 5 · T09 11 · T10 26 · T11 35 · T12 22 = **172 kiểm tra đạt, 0 lỗi** (lần 2: 143) |

Những điều các lần chạy này đã chứng minh (đối chiếu với **chính server** và với **phía nhà cung cấp**, không với bản giả của plugin):

- **Chat thật:** người chơi gõ `@ai ping` vào chat công khai; plugin nhận (sự kiện chat bị hủy: người chơi khác và console không
  thấy dòng đó; người hỏi chỉ nhận bản lặp riêng và câu trả lời `[AI]`). Tiền tố không phân biệt hoa/thường; `@aiping` là chat
  thường; `@ai` trơ trọi chỉ nhận gợi ý. Khi AI chat **tắt**, plugin không đụng tới chat.
- **Nhà cung cấp nhận đúng yêu cầu:** một `POST /chat/completions` với khóa API đúng, tên model đúng, tin nhắn cuối đúng phần
  sau `@ai`, system prompt nêu tên người chơi, danh sách công cụ của một OP (nhóm read, chat, player, world; **không có
  `run_command`**). Thân yêu cầu không chứa token MCP, endpoint id hay khóa API. `audit.log` ghi `chat.request` chỉ với
  người chơi, nhà cung cấp và độ dài câu hỏi, không có nội dung câu hỏi.
- **AI gọi công cụ, server thực thi, kết quả về chat:** `set_time`, `set_block`, `get_block`, `list_players`, `server_info`
  (kể cả chuỗi hai vòng). Thời gian của server thật đổi (đối chiếu `time query daytime`), khối vàng thật xuất hiện (đối chiếu
  `execute if block`), `list_players` trả đúng tên người chơi đang online; `audit.log` ghi `tool.call` với `origin` là
  `chat:<tên>`; chat hiện kết quả và dòng "Tools used: ...". Cổng MCP bên ngoài vẫn phục vụ song song.
- **Phần còn lại của 18 công cụ mà AI Chat được phép dùng (lần 3-5):** AI giả lập gọi từng công cụ với đúng tham số được
  yêu cầu (từ khóa `calltool <tên> <json>`); hiệu quả được đối chiếu **không** bằng câu trả lời của chính công cụ mà bằng
  server (`data get entity`, `execute if block`, `list_worlds`) hoặc bằng thứ client của một người chơi khác nhìn thấy.
  `get_highest_block`: `highest_y` đúng một khối dưới chân người chơi, loại khối và lớp không khí phía trên khớp console;
  `scan_area` bán kính 1 đếm 27 khối thật (9 không khí, 9 đất, 9 cỏ, không khối nào ở chunk chưa nạp). `set_weather` mưa,
  sấm (có `duration_seconds`), tạnh: `list_worlds` đọc lại `raining`/`thundering`, mức mưa/sấm phía client của người chơi
  khác lên trên 0,9 (đầy là 1) rồi về đúng 0. `set_gamemode` survival/adventure/creative: `playerGameType` của server là
  0/2/1, client ở chế độ adventure. `give_item` 3 bánh mì: kho đồ trong dữ liệu server tăng đúng 3 và client thấy;
  `command_block` bị từ chối ("can never be given") và kho không có. `teleport_player`: `Pos` trong dữ liệu server đúng
  tọa độ yêu cầu; đích nằm trong khối đặc bị từ chối và người chơi không nhúc nhích; `get_player_info` trả đúng tên, vị
  trí khối và chế độ chơi. `fill_blocks` kính 4×2×3 = 24 khối (hai góc và một khối giữa là kính theo `execute if block`,
  khối kề bên thì không; tool báo placed 24), `only_air` bỏ qua cả 24, vùng 8000 khối bị giới hạn 4096 chặn và không đổi
  gì, điền lại `air` thì kính biến mất. `broadcast_message`: cả ba người chơi nhận `[AI] E2E broadcast hello` và
  `delivered_to` là 3; `send_message`: chỉ người được gọi tên nhận, người chơi không online bị từ chối. `kick_player`:
  từ chối kick OP; kick người chơi thường thì console ghi `lost connection: e2e kick`, client nhận lý do và người đó vào
  lại được. `list_plugins` (nhóm `admin`, bật ở giai đoạn C): liệt kê `UniversalMinecraftMCP` đang bật, ghi `tool.call`
  nhóm `admin`. Mỗi lời gọi ở giai đoạn A (25 lời gọi) có đúng một dòng `tool.call` trong `audit.log` (`origin`
  `chat:<tên>`, đúng nhóm, đúng trạng thái ok/error), và nhà cung cấp thấy đúng hai yêu cầu cho mỗi lời gọi.
- **Hội thoại nhiều lượt:** câu sau dựa vào câu trước; lịch sử riêng từng người, bị giới hạn bởi `max-turns`, `/umcp chat clear`
  chỉ xóa của người gõ, bị bỏ khi người chơi rời server.
- **Đổi nhà cung cấp:** `/umcp chat provider <id>` cho cả bốn dạng yêu cầu: `config.yml` được ghi lại, câu hỏi kế tiếp đi theo dạng
  mới (đúng đường dẫn, đúng tiêu đề khóa/phiên bản), công cụ vẫn làm đổi server thật; `/umcp chat status` gọi danh sách model và
  báo "Connection OK". Nhà cung cấp đã chọn còn nguyên sau `umcp restart` và sau khi khởi động lại cả server.
- **Phân quyền:** người chơi thường bị từ chối AI (`umcp.chat.use`) và cả 15 lệnh quản trị/AI Chat; `credentials.json` và
  `config.yml` không đổi; token MCP vẫn dùng được. AI không bị "dụ" được gọi `run_command` (kể cả khi `tools.groups.console` bật
  và `console` nằm trong `chat.allowed-groups`): công cụ không bao giờ được đưa cho mô hình và lời gọi bị từ chối là "Unknown tool".
  `chat.allowed-groups: [read]` thu hẹp quyền AI của cả OP. Người chơi thường được cấp `umcp.chat.use` dùng được công cụ đọc nhưng
  `set_time` bị từ chối (thiếu `umcp.chat.tools.world`) và thời gian không đổi; cùng cấu hình, OP làm đổi thời gian.
- **Bí mật:** khi AI giả lập cố nói ra token, endpoint id và khóa API, plugin che chúng trước khi tới chat và trước khi vào lịch sử.
  Trong cả lần chạy, không bí mật nào xuất hiện trong tin nhắn của bất kỳ người chơi nào, thân yêu cầu gửi cho nhà cung cấp, log
  console, `audit.log` hay `config.yml`. Một yêu cầu bị từ chối khóa API (có chủ ý) là yêu cầu duy nhất sai khóa.
- **Hiệu năng và độ bền:** với 7 client online, bốn câu hỏi đồng thời khi `max-concurrent-requests` là 3: ba được trả lời, một nhận
  "The AI is busy right now"; nhà cung cấp thấy đúng 3 yêu cầu cùng lúc. Console luôn trả lời dưới 2 giây (chậm nhất 0,05 giây),
  TPS 20,0. Người chơi rời giữa chừng: yêu cầu kết thúc `cancelled` và khe được giải phóng. Mô hình đòi công cụ mãi bị dừng ở 8
  bước (9 yêu cầu). Nhà cung cấp trả 500 / 429 / 401, không kết nối được, hoặc chậm quá hạn: người chơi nhận một câu thông
  báo ngắn (OP thấy thêm một đoạn chi tiết trong ngoặc, không phải dấu vết ngăn xếp); AI Chat chạy lại ngay sau đó. Sau cả
  chuỗi, TPS 20,0, không có `Can't keep up` hay watchdog, không có dòng `ERROR` hay ngoại lệ của plugin (bốn dòng
  `No key layers in MapLike[{}]` là tạp âm của Minecraft khi nạp thế giới phẳng).

**Lần chạy này KHÔNG chứng minh:**

- **Không có dịch vụ AI thật nào được gọi** (mục 5, T05). "AI trả lời" là kịch bản của máy chủ giả: nó chứng minh đường đi
  plugin ↔ HTTP ↔ công cụ ↔ server ↔ chat, **không** chứng minh ChatGPT, Claude hay Gemini chấp nhận yêu cầu viết theo tài liệu,
  hiểu các công cụ này, hay rằng TLS/proxy tới nhà cung cấp hoạt động.
- Người chơi là script (mineflayer): không nhìn thấy màu chữ, hiển thị thanh hành động, bấm-để-sao-chép hay `reply-mode: public`
  như người chơi thật; chưa dùng client Minecraft chính thức; chat có chữ ký (`online-mode=true`) chưa thử.
- Quyền thử bằng OP và một quyền cha trong `permissions.yml`; LuckPerms thật chưa thử; plugin chat khác (định dạng chat, cầu nối
  Discord) cùng lắng nghe `@ai` chưa thử.
- Máy CI nhỏ, thế giới phẳng, không quái vật, tối đa 7 người chơi giả: không nói gì về server đông người. Chỉ **bảy** lần chạy, mỗi lần trên một máy CI mới.
- `/umcp chat provider` đã ghi đúng giá trị vào `config.yml` (nạp lại được sau khi khởi động), nhưng việc nó có giữ **chú thích**
  trong file hay không chưa được kiểm tra.
- Cả 19 công cụ đã chạy trên Paper thật: mọi công cụ mà AI Chat được phép dùng (nhóm `read`, `chat`, `player`, `world` và
  `list_plugins` của nhóm `admin`) đều đã được AI giả lập gọi qua `@ai` và thi hành thật (mục 2.4); `run_command` (nhóm
  `console`, AI Chat không bao giờ đưa cho mô hình) chạy qua cổng ngoài (mục 2.3). Mỗi công cụ chỉ được thử vài tình huống
  (đường chạy thường và vài lỗi chính), không phải mọi tổ hợp tham số: chưa thử thế giới khác qua `world`, `safe=false` của
  `teleport_player`, kho đồ đầy (`not_given_inventory_full`), chế độ spectator, vùng điền lớn đến mức chạm hạn chót thời
  gian (`complete: false`).

## 3. 16 mục kiểm thử bắt buộc (mục 10 của đặc tả)

Cột "Paper thật" là kết quả lần chạy 26-12-2026 (51881065351, mục 2.3); cột "Script" là mã kiểm tra tương ứng trong
`scripts/e2e/e2e_paper_server.py` (mục 6). Mỗi ô nêu luôn điều chưa được kiểm tra.

| # | Mục | Bằng chứng mô phỏng đã có | Paper thật (26-12-2026) | Script |
|---|---|---|---|---|
| 1 | Plugin khởi động trên Paper Server | `PersistenceTest.theSelfTestRunsRealChecksAndPassesOnAHealthyServer` (lõi khởi động + `/umcp test` ở lõi); `ConfigFileTest` nạp `config.yml` mẫu | **ĐẠT** (S01, 15/15): Paper in `Enabling UniversalMinecraftMCP`, không lỗi nạp, `plugins` thấy plugin, cổng MCP nghe, `/umcp test` không có FAIL, JAR không gói lớp Paper | S01 |
| 2 | Tạo Endpoint và Token ban đầu | `GatewayAuthTest.firstRunCreatesCredentialsAndStoresOnlyHashes`, `RotationTest.tokensAndEndpointIdsAreRandomAndLong`, `PersistenceTest.credentialFilesArePrivateOnPosixFileSystems`, `exportFileHoldsTokenBrieflyAndPrivately`, `statusAndUrlsShownOnTheConsoleNeverContainSecrets` | **ĐẠT** (S02, 9/9): `umcp export` ra file quyền 600; token `umcp_` + 43 ký tự, endpoint 24 ký tự; `credentials.json` không chứa token (quyền 600); console không in token/endpoint; không rò ở bất kỳ log nào | S02 |
| 3 | Kết nối MCP | E2E Python (Streamable HTTP, SSE, kỷ nguyên mới) và TypeScript (Streamable HTTP, SSE) | **ĐẠT** (S03, 2/2): `initialize` bằng Bearer; SDK Python chính thức kết nối, liệt kê 7 tool, gọi `server_info`. Chỉ hai client (HTTP thô + SDK), không phải nền tảng AI | S03 |
| 4 | MCP initialize | `ProtocolTest.initializeAdvertisesServerInfoToolsAndInstructions`, `olderClientsGetTheirOwnProtocolVersionAndUnknownOnesGetOurs`, `modernStatelessEraWorksWithoutASession` | **ĐẠT** (S04, 1/1): phiên bản giao thức, `serverInfo` và khả năng `tools` | S04 |
| 5 | tools/list | `ProtocolTest.toolListComesFromTheLiveRegistryAndFollowsThePolicy`, `listedToolsCarrySchemasAndTheApprovalArgumentOnlyWhereNeeded`; `ToolLogicTest` (định nghĩa tool, chú thích `readOnlyHint`...) | **ĐẠT** (S05, 4/4): đúng 7 tool nhóm `read`, đều có `inputSchema` và `readOnlyHint=true`; bật nhóm `console` thì `tools/list` có thêm `run_command` | S05 |
| 6 | tools/call | `ProtocolTest.toolsRunOnTheGameThreadAndReturnRealResults`, `badArgumentsAreRejectedBeforeTheToolRuns`, `ApprovalTest` (11), `ToolLogicTest` (37, phần logic không cần Bukkit), `PaperToolsTest` (4, server Bukkit giả) | **ĐẠT** (S06, 60/60): dữ liệu thật của Paper đối chiếu với lệnh của chính server (`list`, `execute if block`, `time query`); luồng phê duyệt `set_time`; lỗi không làm sập; `run_command` bị từ chối khi nhóm `console` tắt, khi bật thì chỉ lệnh được phép mới chạy, sau phê duyệt; lời gọi không bao giờ được phép bị từ chối ngay, không chờ duyệt. Qua cổng ngoài chỉ có nhóm `read`, `set_time`, `run_command`; `set_block`, `fill_blocks`, `set_weather`, nhóm `player` đã chạy qua `@ai` (mục 4) | S06 |
| 7 | Xác thực Token | `GatewayAuthTest.correctTokenAndEndpointAreAccepted`, `bearerSchemeIsCaseInsensitiveButTheTokenIsNot`; E2E "authentication" (6 + 6) và `endpoint-secret` (10); `RotationTest.bothModeNeedsTheTokenAndTheEndpoint` | **ĐẠT** (S07, 2/2) | S07 |
| 8 | Token sai | `GatewayAuthTest.missingWrongTokenAndWrongEndpointAreRefused`, `repeatedWrongTokensLockTheAddressOutEvenForTheRightToken`, `guessingEndpointIdsIsCountedAndLocksTheGuesserOut`, `requestsWithoutAnyCredentialDoNotCountAsGuesses`, `lockoutFollowsTheForwardedClientOnlyBehindATrustedProxy`, `aForgedForwardedForHeaderIsIgnoredWithoutATrustedProxy` | **ĐẠT** (S08, 7/7): 401/404/429 đúng, khóa địa chỉ không ảnh hưởng client khác. Chưa thử sau reverse proxy thật | S08 |
| 9 | Regenerate Token | `RotationTest.regenerateAllKillsOldTokenEndpointSessionsAndStreams`, `regenerateTokenKeepsTheEndpointButKillsTheOldToken`, `regenerateEndpointMovesTheUrlButKeepsTheToken`, `aFailedWriteLeavesTheOldCredentialsActive`, `aRequestThatStartedUnderOldCredentialsIsDiscarded`; E2E regenerate (15 + 10 + 8 và TS 10 + 10) | **ĐẠT** (S09, 12/12): `all`, `token`, `endpoint` qua console; credentials mới dùng được; `credentials.json` không chứa token; `umcp regenerate` gửi qua `run_command` bị từ chối, credentials không đổi. Chưa thử người chơi gõ lệnh trong game (phần hiển thị bấm-để-sao-chép) | S09 |
| 10 | Thu hồi Token cũ | `RotationTest.revokeRefusesEverythingUntilNewCredentialsAreCreated`; E2E revoke | **ĐẠT** (S10, 8/8): cả `regenerate` (3 kiểu) lẫn `revoke all` làm credentials cũ bị từ chối ngay | S10 |
| 11 | Token cũ không thể kết nối lại | `RotationTest.aRevokedTokenStaysRevokedAfterARestart`, `aRevokedEndpointStaysGoneAfterARestart`; E2E "old token + old endpoint → 4xx", "old token + new endpoint → 401", SDK không kết nối được bằng credentials cũ | **ĐẠT** (S11, 3/3): kể cả SDK chính thức; 4 bộ credentials cũ vẫn chết sau khi khởi động lại cả server | S11 |
| 12 | Ngắt session cũ | `RotationTest.regenerateAllKillsOldTokenEndpointSessionsAndStreams`; E2E "regenerate chỉ token cắt phiên đang mở" (10): máy khách Streamable HTTP, SSE và SDK đã xác thực đều bị cắt | **ĐẠT** (S12, 6/6): luồng SSE đang mở bị server đóng; session ID cũ chết dù gửi kèm credentials mới hợp lệ; `umcp sessions` không còn client cũ | S12 |
| 13 | Khởi động lại server | `PersistenceTest.restartKeepsTheTokenAndEndpointButNotTheSessions`, `regeneratedCredentialsArePersistedAcrossRestarts`; E2E restart (8 + 3). Lưu ý: khởi động lại **gateway**, không phải server Minecraft | **ĐẠT** (S13, 9/9): `stop` thoát 0, plugin `Disabling`, cổng đóng; khởi động lại: cùng token + endpoint, phiên cũ mất | S13 |
| 14 | Dữ liệu cấu hình được lưu | `PersistenceTest` (10), `ConfigFileTest` (12), `ConfigCheckTest` (11), `AtomicWriteTest` (10: ghi nguyên tử, giữ quyền tệp), `MiniYamlTest` (8) | **ĐẠT** (S14, 8/8): `config.yml` mẫu được ghi lần đầu; sửa tay + `umcp restart` có hiệu lực; `server.port` đổi vẫn giữ sau khởi động lại; credentials nạp từ đĩa. Việc `/umcp chat ...` ghi lại `config.yml` có giữ chú thích: **chưa** thử | S14 |
| 15 | Server không treo khi AI gọi tools | `ConcurrencyTest.slowToolCallsDoNotStallTheGameThread`, `aStalledMainThreadTimesOutAndTheGatewayStaysResponsive`, `aFloodOfAnonymousRequestsDoesNotBreakTheServer`; `GameThreadTest` (8) — tất cả với **luồng chính giả**, chưa với vòng lặp tick 20 TPS thật | **ĐẠT** (S15, 5/5): 10 client × 20 lần gọi trong 1,3 giây: thành công 200, bận 0, lỗi 0; console trả lời < 0,2 giây; watchdog không kích hoạt; TPS 20,01 sau tải. Máy CI không người chơi; X01 (server tạm dừng) đạt | S15, X01 |
| 16 | Nhiều AI client (nếu có môi trường) | `ConcurrencyTest.manyClientsAtOnceEachKeepTheirOwnSession`, `sseStreamsPerAddressAreCapped`; E2E 8 client song song; hai SDK chính thức độc lập | **ĐẠT** (S16, 3/3): 8 client song song, mỗi client một phiên, không lẫn câu trả lời, `umcp sessions` liệt kê đủ. Là 8 client thô + SDK chính thức, **không** phải nhiều nền tảng AI | S16 |

## 4. 12 mục kiểm thử AI Chat (mục 13 của đặc tả)

Cột "Paper thật" là kết quả các lần chạy từ 22 đến 26-12-2026 (mục 2.4; số kiểm tra trong bảng là của run 51881065351,
172/172), do `scripts/e2e/e2e_paper_ai_chat.py` tạo ra (mục 6.1). "AI giả lập" nghĩa là nhà cung cấp AI là `scripts/e2e/mock_ai_server.py`, **không** phải dịch vụ thật:
mọi dòng đạt ở đây chứng minh đường truyền và hành vi của plugin, không chứng minh một dịch vụ AI thật hoạt động.

| # | Mục | Bằng chứng mô phỏng đã có | Paper thật (22 đến 26-12-2026) |
|---|---|---|---|
| 1 | Người chơi vào server | Không mô phỏng được | **ĐẠT** (T01, 14/14): ba client Minecraft thật (mineflayer) đăng nhập và xuất hiện trong `list` của console, console ghi `joined the game`, không client nào bị kick hay mất kết nối ngoài ý muốn; Paper khởi động hai lần (lần hai sau khi dừng sạch, mã thoát 0) và hai client vào lại; người chơi bị `kick_player` kick cố ý (T07) vào lại được. Là client do script điều khiển, chế độ offline; chưa phải người thật |
| 2 | Gõ `@ai` | `ChatUnitTests.extractPromptKnowsWhatIsAndIsNotATrigger`, `thePrefixMustBeOneWord` (nhận diện từ khóa) | **ĐẠT** (T02, 9/9): `@ai ping` trong chat công khai bị plugin nhận: người chơi khác và console không thấy dòng đó, người hỏi chỉ nhận bản lặp riêng và câu trả lời `[AI]`; `@AI` cũng được; `@aiping` là chat thường; `@ai` trơ trọi chỉ nhận gợi ý; đối chứng: chat thường tới được người khác và không tạo yêu cầu AI |
| 3 | Plugin nhận được tin nhắn | `ChatServiceTest.aPlainAnswerReachesThePlayerWithMarkdownRemovedAndBecomesHistory` (từ điểm vào của lõi) | **ĐẠT** (T03, 3/3): `audit.log` ghi đúng một `chat.request` (người chơi, nhà cung cấp, độ dài câu hỏi; không có nội dung câu hỏi, cả console cũng không); `/umcp chat` của chính người chơi đếm 1 lượt trong hội thoại của họ |
| 4 | Provider nhận được yêu cầu | `ProviderWireTest` (28): dạng yêu cầu/phản hồi của bộ chuyển đổi OpenAI, Anthropic, Gemini **theo tài liệu chính thức**, với máy chủ HTTP giả | **ĐẠT** (T04, 9/9) với **AI giả lập**: nhà cung cấp nhận đúng một `POST /chat/completions` với khóa API đúng, tên model đúng, tin nhắn cuối đúng phần sau `@ai`, system prompt nêu tên người chơi, danh sách công cụ của OP (read, chat, player, world; không có `run_command`); thân yêu cầu không chứa token MCP, endpoint id hay khóa API. Chưa phải dịch vụ thật |
| 5 | AI thật trả lời | — | **CHƯA CHẠY.** Cần dịch vụ AI thật và khóa API của chính bạn; môi trường kiểm thử không có và tôi không xin khóa. Script ghi mục này là *NOT TESTED*, không đếm là đạt hay hỏng |
| 6 | AI gọi MCP Tools | `ChatServiceTest.toolCallsGoThroughTheRealEngineAndRunOnTheGameThread`, `toolResultsAreHandedBackWithTheCallId`, `groupsDisabledOnTheServerAreNeverOfferedAndNeverRunEvenIfTheModelAsks` | **ĐẠT** (T06, 12/12) với AI giả lập: lời gọi `set_time` được plugin chạy thật rồi gửi kết quả về nhà cung cấp ở yêu cầu thứ hai, cùng call id; `audit.log` ghi `tool.call` với `origin` là `chat:<tên>`, nhóm `world`, trạng thái ok; `set_block`; một câu hỏi cần hai vòng công cụ sinh ba yêu cầu (list_players, server_info, trả lời); cổng MCP ngoài vẫn trả lời (HTTP 200) trong lúc AI Chat chạy; mọi công cụ AI được phép dùng đều đã được gọi qua `@ai` (kể cả `get_highest_block`, `scan_area`, `get_player_info` của người chơi online và `list_plugins` ở nhóm `admin`), mỗi lời gọi ở giai đoạn A (25 lời gọi) có đúng một dòng `tool.call` |
| 7 | Server thực thi | `aHighImpactToolRunsAtOnceWithoutAnyAdminApproval` (luồng thực thi trực tiếp, không Admin Approval) | **ĐẠT** (T07, 26/26): thời gian của **server thật** đổi đúng giá trị AI yêu cầu (đối chiếu `time query daytime` của console); khối vàng thật xuất hiện ở tọa độ yêu cầu (đối chiếu `execute if block`: trước **không**, sau **có**). Thực thi trực tiếp, không cần admin duyệt. Cùng cách đối chiếu cho `set_weather`, `set_gamemode`, `give_item`, `teleport_player`, `fill_blocks`, `broadcast_message`, `send_message`, `kick_player` (mục 2.4): hiệu quả đọc ngược từ console, `list_worlds` hoặc client của người chơi khác |
| 8 | Kết quả quay lại chat | `ChatUnitTests` (định dạng, bỏ Markdown, che bí mật, ngắt dòng dài) | **ĐẠT** (T08, 5/5): kết quả công cụ quay lại chat người chơi (`Tool result received: OK ...`) kèm dòng `Tools used: ...`; `get_block` trả `minecraft:gold_block` thật; `list_players` trả đúng tên người đang online (đối chiếu ở phía nhà cung cấp, nơi thấy nội dung đầy đủ) |
| 9 | Hội thoại nhiều lượt | `historyIsPrivatePerPlayerAndClearingOnlyAffectsTheCaller`, `historyIsBoundedAndExpiresWhenIdle` | **ĐẠT** (T09, 11/11) với AI giả lập: câu sau được trả lời từ câu trước và nhà cung cấp nhận cả lượt trước làm lịch sử; hội thoại riêng từng người; `max-turns` 4 làm lượt cũ bị quên; `/umcp chat clear` xóa hội thoại của người gõ; người chơi rời server thì lịch sử bị bỏ (`clear-on-quit`). Chưa thử với mô hình thật |
| 10 | Đổi provider | `statusAndProbeReportTheRealConfiguration` | **ĐẠT** (T10, 26/26): `/umcp chat provider <id>` cho cả bốn dạng yêu cầu (OpenAI-compatible, OpenAI Responses, Anthropic, Gemini): `config.yml` được ghi lại, câu hỏi kế tiếp đi đúng đường dẫn và dạng yêu cầu mới, công cụ vẫn làm đổi server thật, `/umcp chat status` gọi danh sách model và báo `Connection OK`; nhà cung cấp đã chọn còn nguyên sau `umcp restart` và sau khi khởi động lại cả server; id lạ bị từ chối; không dòng nào của `config.yml` bị báo nhầm là gõ sai. Việc `config.yml` có giữ chú thích: chưa kiểm tra |
| 11 | Phân quyền người chơi | `whatThePlayerMayNotUseStaysBlockedAndNeverRuns`, `theAllowedGroupsSettingStillNarrowsWhatTheAiMayUse`, `theConsoleGroupIsNeverAvailableFromChatWhateverTheConfigSays`; `AdapterLogicTest` (giao ba lớp quyền) | **ĐẠT** (T11, 35/35): người chơi thường bị từ chối AI và cả 15 lệnh quản trị/AI Chat, `credentials.json` và `config.yml` không đổi; `run_command` không bao giờ được đưa cho mô hình (kể cả khi nhóm `console` bật và nằm trong `chat.allowed-groups`) và lời gọi bị từ chối; `allowed-groups: [read]` thu hẹp quyền cả OP; người chơi thường có `umcp.chat.use` chỉ dùng được công cụ đọc, `set_time` bị từ chối và thời gian không đổi; token, endpoint id, khóa API bị che trong câu trả lời và không có trong bất kỳ tin nhắn, thân yêu cầu, log, `audit.log` hay `config.yml`; giới hạn độ dài, một yêu cầu một lúc, `chat off/on`. Quyền thử bằng OP và quyền cha trong `permissions.yml`, chưa thử LuckPerms |
| 12 | Hiệu năng server | `ChatServiceTest.theGameThreadStaysResponsiveWhileChatRequestsRun`, `manyPlayersAtOnceGetTheirOwnAnswersWithoutMixups` | **ĐẠT** (T12, 22/22) với AI giả lập: 7 client online, bốn câu hỏi đồng thời với giới hạn 3: ba được trả lời, một nhận `busy`, nhà cung cấp thấy đúng 3 yêu cầu cùng lúc; console trả lời dưới 2 giây và TPS 20,0 khi đó và sau cả chuỗi tải; rời giữa chừng → `cancelled`; vòng công cụ vô hạn bị dừng ở 8 bước; lỗi 500/429/401/không kết nối/quá hạn đều ra thông báo ngắn và chat chạy lại ngay; không `Can't keep up`, không `ERROR` của plugin. Máy CI nhỏ, 7 người chơi giả |

Mười một mục đạt cần client Minecraft đăng nhập vào server, nên `e2e_paper_ai_chat.py` dùng mineflayer. Mục 5 cần khóa API do
chính bạn cấp; cách chạy nó bằng tay nằm ở mục 7 (phần B). Bảng này **không** nói rằng AI Chat "đã hoàn thành": nó nói 11 trên
12 mục đã chạy trên Paper thật với AI giả lập, còn mục 5 thì chưa.

## 5. Kiểm thử đột biến: test có thật sự bắt lỗi không

Mỗi "mutant" là một **bản sao** của mã (hoặc của `config.yml` mẫu) bị cố ý làm hỏng ở đúng một chỗ; bộ test liên quan
được chạy trên bản sao đó và **phải thất bại**. Mutant nào test không bắt được ("sống sót") chỉ ra một chỗ test còn yếu.
Chạy ngày 20-12-2026 bằng `javac` + JUnit (không phải Maven); mã thật không bị sửa.

| Bộ mutant | Số mutant | Bị bắt | Sống sót | Test chạy trên mỗi bản sao |
|---|---|---|---|---|
| Lõi `umcp-core` | 31 | 31 | 0 | `ChatUnitTests`, `ChatServiceTest`, `ApprovalTest` |
| Phần Paper thuần | 65 | 65 | 0 | `AdapterLogicTest`, `ConfigCheckTest`, `ConfigFileTest`, `GameThreadTest`, `FmtTest`, `ThrottleTest`, `AtomicWriteTest` |
| `config.yml` mẫu | 28 | 28 | 0 | `ConfigFileTest` |

Những nhóm lỗi đã được thử:

- **Luồng thực thi trực tiếp của AI Chat (sau khi bỏ Admin Approval):** AI Chat lại đòi phê duyệt; luồng phê duyệt của
  gateway ngoài bị bỏ qua; engine bỏ qua quyền của người gọi hoặc nhóm tool đang tắt; AI Chat bỏ qua giới hạn tốc độ gọi
  tool; `confirmation_id` lạ từ AI không bị coi là tham số sai; người chơi thoát giữa chừng mà các tool còn lại vẫn chạy;
  nhóm `console` lọt vào AI Chat dù cấu hình thế nào; `allowed-groups` và quyền riêng của người chơi bị bỏ qua.
- **Che bí mật và định dạng trả lời:** token lọt qua bước Markdown, cắt chuỗi giữa cặp emoji (surrogate), ngắt dòng, giới
  hạn độ rộng.
- **Bộ chuyển đổi nhà cung cấp:** lược đồ tool cho Gemini (`nullable`, `enum`, thuộc tính không kiểu), lược đồ rỗng, đặt lại
  tên tool khi trùng, thứ tự provider, tên người chơi trong system prompt, URL chứa thông tin đăng nhập.
- **Lệnh và quyền của adapter Paper:** quyền từng lệnh con (`status`, `credentials`, `regenerate`, `confirm`, `chat`...),
  gợi ý Tab (không gợi ý lệnh người dùng không có quyền), thông điệp song ngữ, ảnh chụp quyền, `plugin.yml` (đổi lớp chính,
  thiếu/thừa quyền).
- **Chạy việc trên luồng game:** hàng đợi tự chờ chính nó, người gọi đã rời đi, tắt plugin khi còn việc chờ, nhận việc
  sau khi tắt, nền tảng từ chối lên lịch làm người gọi treo mãi.
- **Ghi tệp nguyên tử và định dạng:** ghi đè trực tiếp, để lại tệp tạm, mất quyền tệp, định dạng thời gian/độ dài.
- **Kiểm tra cấu hình khi nạp:** khóa không dùng không được báo, nhóm tool lạ hoặc nhóm AI Chat lạ bị lờ đi, bộ theo dõi
  "khóa đã đọc" quên mất mục trong danh sách hoặc trong nhánh con.
- **`config.yml` mẫu:** mặc định bị đổi thành kém an toàn (nhóm `world`/`console` bật sẵn, `world` không cần xác nhận,
  AI Chat bật sẵn, trả lời công khai, `console` hoặc `admin` lọt vào nhóm của AI Chat, bind `0.0.0.0`, TLS bật sẵn khi
  chưa có keystore, danh sách `allowed` điền sẵn, tắt xác nhận thao tác phá hủy, `allowed-origins: ["*"]`, đổi chế độ xác
  thực), bí mật nằm sẵn trong file (khóa API, mật khẩu keystore), `model` điền sẵn, lỗi cú pháp (tab, CRLF, BOM, `@`
  không trích dẫn, mức ưu tiên listener sai), khóa gõ sai hoặc bị xóa.

Giới hạn của kết quả này: các lỗi do chính người viết bộ test nghĩ ra, nên chúng cho thấy test phát hiện được **những lỗi
đó**, không chứng minh không còn lỗi nào khác. Mọi test vẫn chạy với luồng chính giả, không phải Paper thật. Các script tạo
mutant là công cụ cục bộ trong môi trường viết mã và chưa nằm trong kho.

## 6. Script kiểm thử Paper thật (đã chạy trên Paper 1.21.11: gateway 160/160, AI Chat 172/172)

`scripts/e2e/e2e_paper_server.py` tải một server Paper, nạp JAR, rồi chạy các bước dưới đây qua HTTP thật và console
thật của server. Mỗi lệnh dành cho client lỗi dùng một địa chỉ `X-Forwarded-For` giả riêng (cấu hình mẫu tin cậy địa chỉ
loopback như proxy) để khóa tạm thời không chạm vào client tốt.

| Mục | Kiểm tra chính |
|---|---|
| S01 | Paper in `Enabling UniversalMinecraftMCP`, không lỗi nạp; `plugins` thấy plugin; cổng MCP nghe; `/umcp test` không có dòng FAIL; JAR có `plugin.yml`, `config.yml`, lớp `UmcpPlugin` và `UmcpCore`, và **không** gói sẵn lớp Paper/Bukkit |
| S02 | `/umcp export` từ console ra `connection-info.txt` (quyền 600); token đúng dạng `umcp_` + 43 ký tự; endpoint 24 ký tự; `credentials.json` **không** chứa token; `/umcp credentials` trên console không in token/endpoint; không token hay endpoint nào xuất hiện trong console hoặc bất kỳ file log nào của cả lần chạy |
| S03-S04 | `initialize` bằng Bearer token; phiên bản giao thức, `serverInfo`, khả năng `tools`; SDK Python chính thức kết nối, liệt kê và gọi `server_info` |
| S05 | `tools/list` với `config.yml` mẫu: **đúng 7 tool** nhóm `read`, đều có `inputSchema` và `readOnlyHint=true`; bật nhóm `console` thì có thêm `run_command` |
| S06 | Dữ liệu thật, đối chiếu với **chính lệnh của server**: `server_info` khớp phiên bản trong log khởi động; `list_players` khớp `list`; `get_block` ở đáy thế giới ra `minecraft:bedrock` và khớp `execute if block` của server; `get_highest_block`, `scan_area`; lỗi (người chơi offline, tham số sai, tool lạ, tool nhóm đang tắt) là lỗi tool chứ không phải sập; luồng phê duyệt của gateway ngoài cho `set_time` (không chạy ở lần gọi đầu, `/umcp pending`, `/umcp confirm`, chạy đúng một lần, kết quả khớp `time query daytime`); `run_command` bị từ chối khi nhóm `console` tắt; khi bật (`capture-output` tắt rồi bật): lệnh được phép phải duyệt, bị `deny` thì không chạy; lệnh, block, item hay giá trị không bao giờ được phép bị từ chối ngay, không tạo yêu cầu duyệt; `say`/`me` giữ tên `Server` khi bật `capture-output`; `audit.log` ghi đủ |
| S07-S08 | token đúng được nhận (Bearer viết thường cũng được); không có/sai/cắt ngắn token → 401 kèm `WWW-Authenticate`; endpoint sai → 404; token trong query string không được coi là xác thực; sai liên tục thì địa chỉ đó bị khóa (429) mà client khác không ảnh hưởng |
| S09-S12 | `/umcp regenerate all|token|endpoint confirm` và `/umcp revoke all confirm` qua console; token/endpoint mới dùng được, cũ bị từ chối (cả trộn cũ-mới); **session ID cũ chết dù gửi kèm credentials mới hợp lệ**; luồng SSE đang mở bị server đóng; `/umcp sessions` không còn thấy client cũ; `credentials.json` không chứa token nào |
| S13-S14 | sửa `config.yml` + `/umcp restart` (tool nhóm `world` xuất hiện); dừng hẳn Paper (mã thoát 0, plugin `Disabling`, cổng đóng, luồng SSE kết thúc), đổi `server.port`, khởi động lại: cùng token + endpoint còn dùng được, credentials nạp từ đĩa (file không đổi), mọi credentials cũ vẫn chết, không còn `connection-info.txt` |
| S15 | 10 client x 20 lần gọi (`scan_area`, `get_block`...) trong khi console bị hỏi liên tục: mọi lệnh gọi quay về (không timeout/reset), phần lớn thành công, console luôn trả lời < 15 giây, watchdog của Paper không kích hoạt, server vẫn bình thường sau đó |
| S16 | 8 client song song mỗi client một phiên riêng, câu trả lời không lẫn nhau, `/umcp sessions` liệt kê đủ |
| X01 | (tùy chọn) `pause-when-empty-seconds=10`: trước hết xác nhận server thật sự tạm dừng (đồng hồ game đứng yên), rồi đọc và ghi qua MCP, rồi xác nhận server vẫn đang tạm dừng. Chỉ thông tin, không quyết định mã thoát. Đạt 6/6 từ 24-12-2026 |

Script này **không** thay được bạn ở những chỗ cần con người hoặc dịch vụ thật: giao diện Claude/ChatGPT/Gemini thật, hành vi
của reverse proxy/TLS thật. (Chat `@ai` trong game được thử bằng một script riêng, mục 6.1.)

**Cách script đã được kiểm chứng:** trước khi chạy trên Paper, các hàm máy khách HTTP/MCP của script (đăng nhập, `initialize`,
`tools/list`, `tools/call`, 401/404, token trong query string, Bearer viết thường, luồng SSE bị đóng khi regenerate, session
ID cũ bị từ chối khi gửi kèm credentials mới, SDK Python chính thức, luồng phê duyệt, che token trong log) đã chạy với gateway
Java thật và tool `test_*`: 31/31. Phần điều khiển tiến trình Paper (console, chờ `Done`, `stop`), đọc `connection-info.txt`
thật và các câu đối chiếu với lệnh của server (`list`, `execute if block`, `time query`) được chạy lần đầu trên CI ngày
21-12-2026 và đạt ngay lần đầu (mục 2.3). Điều đó không có nghĩa script bắt được mọi lỗi: nó chỉ kiểm tra những gì liệt kê ở
bảng trên.

Cách đọc kết quả mà không cần tải artifact (nhiều môi trường không tải được): `scripts/ci/show_paper_logs.py` in vào log của job
các kiểm tra hỏng, phần cuối `latest.log`, `audit.log` và khóa cấu hình hiệu lực (đã che token/endpoint), đồng thời ghi bảng
S01-S16 vào trang tóm tắt của lần chạy.

### 6.1. Script AI Chat (đã chạy bảy lần trên Paper 1.21.11; lần gần nhất 172/172)

Ba file: `scripts/e2e/e2e_paper_ai_chat.py` (điều phối), `scripts/e2e/mock_ai_server.py` (AI giả lập, bốn dạng yêu cầu) và
`scripts/e2e/chat_bot.mjs` (điều khiển client Minecraft thật bằng mineflayer). Job `paper-chat-test` trong
`.github/workflows/build.yml` chạy chúng; muốn chạy: *Actions → Build and test → Run workflow*, tick `run_chat_test` và
`accept_eula` (bạn xác nhận đã đọc EULA của Minecraft). Kết quả hiện trong log của job, trang tóm tắt và artifact
`paper-chat-test-logs` (báo cáo JSON, `latest.log`, `audit.log`, `config.yml`; token/endpoint đã che).

Cách làm: script tạo một server Paper mới, nạp JAR vừa build, ghi `config.yml` (ngôn ngữ `en`, nhóm `chat`/`player`/`world`
bật, sáu nhà cung cấp: bốn dạng yêu cầu trỏ tới máy chủ giả, một nhà cung cấp dùng khóa sai, một nhà cung cấp trỏ tới cổng
không có ai lắng nghe), rồi cho các client mineflayer vào server. Mỗi bước vừa điều khiển người chơi vừa **đối chiếu ba phía**: server (console,
`audit.log`, `config.yml`, thế giới), nhà cung cấp (mọi yêu cầu nó nhận được) và những gì người chơi nhìn thấy. AI giả lập có từ khóa `calltool <tên công cụ> <json>`
để gọi đúng một công cụ với đúng tham số, và `chat_bot.mjs` có lệnh `state` cho biết client của một người chơi thấy gì (vị
trí, chế độ chơi, mức mưa/sấm, đồ trong kho).

| Giai đoạn | Nội dung |
|---|---|
| A | T01-T04, T06-T12: vào server, `@ai`, nhà cung cấp, công cụ, hội thoại, đổi nhà cung cấp, quyền, tải đồng thời và các lỗi nhà cung cấp; sau T12 là phần mở rộng của T06/T07 cho các công cụ còn lại (`t06b_more_tools`) |
| B | Đổi nhà cung cấp bằng lệnh rồi `umcp restart` (lựa chọn còn nguyên); `chat.allowed-groups: [read]`; nhà cung cấp trả quá chậm |
| C | Khởi động lại cả server; bật nhóm `admin` và `console` ở cả hai chỗ: AI gọi được `list_plugins` nhưng vẫn không có `run_command`; người chơi thường được cấp `umcp.chat.use` |

**Cách script đã được kiểm chứng trước khi chạy trên Paper:** máy chủ giả đã chạy với **chính các lớp bộ chuyển đổi của plugin**
trên cả bốn dạng yêu cầu (36/36, cục bộ); `config.yml` mà script sinh ra được đọc bằng bộ đọc cấu hình thật của plugin
(`ChatSettings`) và không có cảnh báo ngoài cảnh báo mong đợi của nhóm `console`; phần điều khiển client chạy được với một gói
mineflayer giả (13/13). Lần chạy thật đầu tiên (mục 2.4) vẫn lộ ra hai sai sót **của script** (một kỳ vọng sai về lúc AI chat tắt và
một bộ quét log quá nhạy), đã sửa cho khớp với thiết kế ghi trong mã; kiểm tra mới về lúc AI chat tắt vẫn đòi không có yêu cầu nào
tới nhà cung cấp và không có dòng `[AI]` nào.

Phần mở rộng ngày 23-12 cũng vậy: lần chạy thật đầu lộ ra một giả định sai về mineflayer (cờ `isRaining` ra ngược) và một
lỗi nhỏ **thật** của plugin (`delivered_to` của `broadcast_message` đếm cả console); cả hai đã sửa và chạy lại.

**Mục 5 (AI thật):** script không gọi dịch vụ thật và ghi mục này là *NOT TESTED*. Nếu bạn muốn CI chạy nó, bạn tự thêm khóa API
làm *secret* của kho GitHub (tôi không bao giờ nhìn thấy khóa) rồi tôi viết thêm một bước chạy tùy chọn dùng secret đó; hiện chưa có.

## 7. Kiểm thử thủ công trên server thật (nếu bạn không dùng CI)

Chuẩn bị: một server Paper (ghi lại phiên bản), JAR trong `plugins/`, JDK đúng phiên bản. Mỗi bước ghi **PASS/FAIL** và
chép dòng log liên quan vào báo cáo. Tuyệt đối không dán token vào bất kỳ đâu.

**A. 16 mục của đặc tả**

1. Khởi động Paper: console có `Enabling UniversalMinecraftMCP`, không lỗi; `/plugins` thấy plugin màu xanh; `/umcp test` không có `[FAIL]`.
2. Lần đầu: `/umcp credentials` (người chơi OP) hiện URL + token; hoặc `/umcp export` rồi mở file `connection-info.txt` trong thư mục dữ liệu ngay (tự xóa). Kiểm tra: file `credentials.json` không chứa token (chỉ băm).
3. Kết nối MCP bằng một client MCP thật (ví dụ Claude Code: `claude mcp add --transport http umcp <URL> --header "Authorization: Bearer <token>"` rồi `/mcp`).
4. `initialize`: client báo kết nối thành công, thấy tên server và phiên bản.
5. `tools/list`: client liệt kê đúng các tool nhóm `read` (7 tool) với cấu hình mẫu.
6. `tools/call`: gọi `server_info`, `list_worlds`, `get_block`; so với console (`version`, `list`, `execute if block`).
7. Xác thực: đúng token → được; (curl hoặc client) không token → 401.
8. Token sai (chỉ vài lần, tránh khóa địa chỉ của chính bạn): 401; endpoint sai: 404.
9. `/umcp regenerate all confirm` → URL + token mới được hiện cho người chạy lệnh.
10. Credentials cũ bị thu hồi: client cũ nhận lỗi ngay lần gọi kế tiếp; thử cả `/umcp revoke all confirm` (mọi thứ bị từ chối cho đến khi regenerate).
11. Dùng lại token/endpoint cũ, kể cả sau khi khởi động lại server: bị từ chối.
12. Client đang kết nối trước regenerate: lần gọi kế tiếp thất bại, phải kết nối lại bằng credentials mới; `/umcp sessions` không còn phiên cũ.
13. `/stop` rồi khởi động lại Paper: cùng token/endpoint vẫn dùng được (nếu không bị regenerate); phiên cũ mất.
14. Sửa `config.yml` (ví dụ `tools.groups.world.enabled: true`) + `/umcp restart`; rồi dừng/khởi động lại Paper: cấu hình còn nguyên; `/umcp tools` phản ánh đúng.
15. Trong lúc client gọi `scan_area` liên tục, gõ lệnh trong game/console: không giật; `/tps` ổn định; log không có `Can't keep up`/watchdog.
16. Hai client MCP khác nhau (ví dụ Claude Code và MCP Inspector) cùng lúc: mỗi bên một phiên (`/umcp sessions`).

**B. 12 mục AI Chat** (cần khóa API của chính bạn đặt qua biến môi trường, `chat.enabled: true`, một provider có `model`).
CI đã chạy 11 trong 12 bước này với AI giả lập (mục 2.4); **bước 5 chỉ làm được ở đây**, và các bước khác đáng làm lại bằng
mắt người với AI thật, vì chỉ lúc đó bạn thấy màu chữ, thanh hành động và cách mô hình thật dùng công cụ:

1. Một tài khoản vào server. 2. Gõ `@ai xin chào`. 3. Console/audit có `chat.request` (không có nội dung tin nhắn).
4. `/umcp chat status` báo provider nhận kết nối. 5. AI trả lời thật trong chat. 6. Hỏi "ai đang online?": AI gọi tool
đọc. 7. Hỏi AI làm việc cần quyền (ví dụ đổi thời gian) với tài khoản có `umcp.chat.tools.world`: thực thi ngay, không cần
admin; thử với tài khoản **không** có quyền: bị từ chối. 8. Kết quả hiện trong chat đúng chế độ `reply-mode`. 9. Hỏi tiếp một
câu dựa trên câu trước. 10. `/umcp chat provider <id>` đổi nhà cung cấp, rồi hỏi lại. 11. Hai tài khoản với quyền khác nhau;
`/umcp chat clear` chỉ xóa lịch sử của chính mình. 12. Trong lúc chat, `/tps` không tụt.

## 8. Điểm mù đã biết

- Mã Paper **biên dịch được** với `paper-api` thật và **đã chạy trên Paper 1.21.11** cho các đường mã mà S01-S16 và T01-T12
  đi qua (mục 2.3, 2.4): gồm bộ lắng nghe chat, quyền Bukkit của người chơi, lệnh `/umcp` do người chơi gõ và cả 19
  công cụ Minecraft. Những chỗ gọi Bukkit/Paper chưa ai chạm tới: hoàn thành lệnh bằng
  Tab, và các tham số hiếm của công cụ (thế giới khác, `safe=false`, kho đồ đầy, chế độ spectator). `paper-api` là bản
  SNAPSHOT nên kết quả biên dịch có thể đổi theo thời gian.
- Maven/Surefire đã chạy trên CI và nhặt đúng các lớp test (lần mới nhất 196 + 132), nhưng chỉ trên Linux với Temurin 21; Windows và các
  JDK khác chưa thử.
- Bộ lắng nghe chat đã chạy trên Paper thật (người chơi khác và console không thấy dòng `@ai`), nhưng chỉ khi plugin này là plugin
  chat duy nhất. Plugin khác (định dạng chat, cầu nối Discord, ghi log chat) có thể thấy dòng đó hay không còn tùy mức ưu tiên
  (`chat.listener-priority`): chưa thử. Client chính thức, chat có chữ ký (`online-mode=true`) và LuckPerms cũng chưa thử.
- TPS dưới tải: đã đo trên một máy CI trống (khoảng 20,0 sau 200 lần gọi tool ở các lần chạy); chưa đo trên server đông người hay phần cứng thật.
  Các test "không treo" ở mục 2.1/2.2 dùng luồng chính giả; chỉ S15 dùng luồng chính thật.
- Bộ lọc lệnh của `run_command` chỉ đọc văn bản lệnh: lệnh của plugin khác hay `data`, `clone`... vẫn có thể dẫn tới việc
  nguy hiểm, nên ranh giới thật là danh sách cho phép (`tools.run-command.allowed`) và phê duyệt của admin. Lệnh của plugin
  khác mà in tên người gửi vẫn sẽ hiện `FeedbackForwardingSender` khi `capture-output` bật; output của `msg`/`tell` khi đó
  không được thu về.
- Lớp TLS tích hợp sẵn, hành vi sau reverse proxy thật (`trusted-proxies`), SSE bị kẹt khi máy khách không đọc: chưa thử.
- Việc `/umcp chat on|off|provider` ghi `config.yml`: giá trị được ghi đúng và nạp lại được (mục 2.4); có giữ **chú thích**
  trong file hay không thì chưa biết (Bukkit); luôn sao lưu trước.
- Paper 26.x: **biên dịch được** với `paper-api` 26.4.1.build.77-alpha (CI, 20-12-2026, 194 + 122 test đơn vị xanh) nhưng chưa
  biết server 26.x có nạp và chạy được không. Chỉ Paper 1.21.11 build 133 đã chạy plugin này (log của Paper báo bản này
  "cũ hơn bản ổn định mới nhất 6 bản", bản mới nhất lúc đó là 26.3).
- `pause-when-empty-seconds` bật (Paper mặc định tắt, `-1`): `server_info`, `get_block` và `set_time` vẫn chạy khi server
  tạm dừng (X01, mục 2.3). Các công cụ khác chưa thử ở trạng thái đó.
- Dạng yêu cầu/phản hồi của OpenAI, Anthropic, Gemini lấy từ tài liệu chính thức và đã chạy với **máy chủ giả** do chúng tôi
  viết theo cùng tài liệu đó; chưa lần nào gọi dịch vụ thật. Nếu máy chủ giả và plugin hiểu sai tài liệu theo cùng một cách thì
  kiểm thử không phát hiện được: chỉ lần gọi thật (mục 5 của AI Chat) mới trả lời.
- Test dùng `MapConfigSource` khác `BukkitConfigSource` ở chỗ `getStringList` không nhận chuỗi đơn: một chênh lệch đã biết
  giữa bản giả và bản thật.
