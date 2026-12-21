# Báo cáo kiểm thử

Universal Minecraft MCP Connector · tác giả **King Cat Uia** · cập nhật 21-12-2026

## 0. Đọc trước: dự án CHƯA hoàn thành

Chính bạn đã yêu cầu: *"Không đánh dấu hoàn thành chỉ dựa trên kiểm thử tĩnh"*, *"Không đánh dấu hoàn thành nếu chưa
build thành công"*, *"Không tuyên bố hoàn thành nếu chưa kiểm thử trên Paper Server thật"*. Plugin nay **đã build và đã
chạy trên một server Paper thật** (16/16 mục của đặc tả, mục 2.3), nhưng phần AI Chat (mục 13 của đặc tả) **chưa được kiểm
thử trên Paper**, nên dự án **chưa được đánh dấu hoàn thành**:

| Việc | Tình trạng |
|---|---|
| Mã nguồn Java (lõi `umcp-core` + adapter `umcp-paper`) | Đã viết đủ. |
| Build bằng Maven ra `UniversalMinecraftMCP.jar` | **Đã build thành công trên GitHub Actions (20-12-2026 và các lần sau):** `mvn -B -ntp package` xanh, JAR khoảng 414 KB (mục 2.1). Nơi viết mã không tải được `repo.maven.apache.org` và `repo.papermc.io` (proxy trả HTTP 403), nên JAR lấy từ mục *Artifacts* của lần chạy trên GitHub. |
| Chạy plugin trên server Paper thật | **Đã chạy một lần (21-12-2026)** trên Paper **1.21.11 build 133** (Temurin 21.0.13, GitHub Actions): plugin nạp được, phục vụ MCP, tắt và bật lại sạch (mục 2.3). Giới hạn: máy chủ chạy không giao diện, chế độ offline, thế giới phẳng, **chưa có người chơi thật vào**; chưa thử Paper 26.x. |
| 16 mục kiểm thử thực tế (mục 10 của đặc tả) | **16/16 đạt trên Paper 1.21.11** (113 kiểm tra, 0 lỗi; mục 2.3 và 3). Các giới hạn nằm ngay trong từng mục. |
| 12 mục kiểm thử AI Chat | **Chưa chạy trên Paper.** Logic có test với AI giả lập; chưa gọi dịch vụ AI thật, chưa có người chơi vào server thật (mục 4). |
| Tương thích ChatGPT / Claude / Gemini | **Không tuyên bố.** Hướng dẫn kết nối dựa trên tài liệu chính thức đã đọc, chưa thử thật. |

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

### 2.3. Trên server Paper thật (21-12-2026, GitHub Actions, job `paper-test`)

Lần chạy 50698601232 (commit `31ad624`, khởi chạy tay với `run_paper_test`, `accept_eula`, Paper `1.21.11`, Java 21): job
`paper-test` **xanh**, mất 1 phút 15 giây. Bạn đã đồng ý EULA của Minecraft cho các lần chạy này (trả lời "Đồng ý, hãy chạy").

| Thứ | Giá trị |
|---|---|
| Server | Paper **1.21.11 build 133** (tải bằng API Fill của PaperMC, đã kiểm sha256), Temurin 21.0.13 |
| JAR | đúng file `UniversalMinecraftMCP.jar` do job `build` của **cùng lần chạy** tạo ra |
| Cách chạy | `scripts/e2e/e2e_paper_server.py`: Paper thật, console thật, HTTP thật tới plugin; SDK MCP Python chính thức làm một client |
| Kết quả | **S01-S16 đều đạt: 113 kiểm tra đạt, 0 lỗi** (S01 15, S02 9, S03 2, S04 1, S05 3, S06 21, S07 2, S08 7, S09 11, S10 8, S11 3, S12 6, S13 9, S14 8, S15 5, S16 3) |
| Dòng `ERROR` của server | 4 dòng `No key layers in MapLike[{}]` do chính Minecraft in khi nạp thế giới phẳng mà script tạo (tạp âm của môi trường thử, không phải của plugin). Không có ngoại lệ hay cảnh báo nào của plugin, ngoài cảnh báo khóa địa chỉ do bài "token sai" cố ý gây ra. |

Những điều lần chạy này đã chứng minh (đều đối chiếu với **chính server**, không với bản giả):

- `server_info` trả Paper `1.21.11-133-55000b1`, khớp dòng log khởi động; `list_players` khớp lệnh `list` của server;
  `get_block` ở đáy thế giới ra `minecraft:bedrock` và khớp `execute if block` của server.
- Tham số sai, tool lạ, tool của nhóm đang tắt, người chơi không online: đều là lỗi tool, server vẫn trả lời; `run_command` bị từ chối.
- Xác thực: không/sai/cắt ngắn token → 401 kèm `WWW-Authenticate`; endpoint sai → 404; token trong query string không được nhận;
  sai liên tục thì khóa địa chỉ (429) mà client khác không bị ảnh hưởng.
- Regenerate `all`/`token`/`endpoint` và `revoke all` qua console: credentials cũ bị từ chối (kể cả trộn cũ-mới), luồng SSE
  đang mở bị server đóng, **session ID cũ chết dù gửi kèm credentials mới hợp lệ**, `umcp sessions` không còn client cũ,
  `credentials.json` không chứa token nào.
- `umcp restart` giữ nguyên credentials và cắt phiên cũ. Dừng hẳn Paper (mã thoát 0, plugin `Disabling`, cổng đóng), đổi
  `server.port` sang 46339 rồi khởi động lại: cùng token + endpoint dùng được, credentials nạp từ đĩa, 4 bộ credentials cũ vẫn chết.
- Luồng phê duyệt của gateway ngoài với `set_time`: lần gọi đầu không chạy, `umcp pending` liệt kê, `umcp confirm`, chạy đúng
  một lần, và `time query daytime` của server khớp.
- 8 client song song mỗi client một phiên; 10 client × 20 lần gọi trong 1,2 giây: thành công 200, bận 0, lỗi 0; console luôn trả
  lời (3 lần hỏi, chậm nhất 0,22 giây); watchdog của Paper không kích hoạt; 0 cảnh báo `Can't keep up`; TPS 20,02 sau tải.
- Không token và không endpoint id nào xuất hiện trong console hay bất kỳ file log nào của cả lần chạy; `audit.log` ghi các
  thay đổi credentials.

**Lần chạy này KHÔNG chứng minh:** chưa có người chơi thật vào server (`online_players` luôn là 0, chế độ offline, thế giới
phẳng do script tạo); chỉ nhóm `read` và `set_time` (qua phê duyệt) được chạy, còn `set_weather`, `set_block`, `fill_blocks`, nhóm
`player` chưa; quyền trong game (Bukkit permission, LuckPerms), gợi ý Tab, lệnh `/umcp` do người chơi gõ chưa; TLS tích hợp và
reverse proxy thật chưa; mục 16 là 8 client thô + SDK chính thức chứ **không** phải nhiều nền tảng AI; máy CI chậm hơn và
trống hơn một server thật nên TPS 20 không nói gì về server đông người; Paper 26.x và `pause-when-empty` (X01) chưa chạy; chỉ
có **một** lần chạy, chưa lặp lại nhiều lần.

## 3. 16 mục kiểm thử bắt buộc (mục 10 của đặc tả)

Cột "Paper thật" là kết quả lần chạy 21-12-2026 (mục 2.3); cột "Script" là mã kiểm tra tương ứng trong
`scripts/e2e/e2e_paper_server.py` (mục 6). Mỗi ô nêu luôn điều chưa được kiểm tra.

| # | Mục | Bằng chứng mô phỏng đã có | Paper thật (21-12-2026) | Script |
|---|---|---|---|---|
| 1 | Plugin khởi động trên Paper Server | `PersistenceTest.theSelfTestRunsRealChecksAndPassesOnAHealthyServer` (lõi khởi động + `/umcp test` ở lõi); `ConfigFileTest` nạp `config.yml` mẫu | **ĐẠT** (S01, 15/15): Paper in `Enabling UniversalMinecraftMCP`, không lỗi nạp, `plugins` thấy plugin, cổng MCP nghe, `/umcp test` không có FAIL, JAR không gói lớp Paper | S01 |
| 2 | Tạo Endpoint và Token ban đầu | `GatewayAuthTest.firstRunCreatesCredentialsAndStoresOnlyHashes`, `RotationTest.tokensAndEndpointIdsAreRandomAndLong`, `PersistenceTest.credentialFilesArePrivateOnPosixFileSystems`, `exportFileHoldsTokenBrieflyAndPrivately`, `statusAndUrlsShownOnTheConsoleNeverContainSecrets` | **ĐẠT** (S02, 9/9): `umcp export` ra file quyền 600; token `umcp_` + 43 ký tự, endpoint 24 ký tự; `credentials.json` không chứa token (quyền 600); console không in token/endpoint; không rò ở bất kỳ log nào | S02 |
| 3 | Kết nối MCP | E2E Python (Streamable HTTP, SSE, kỷ nguyên mới) và TypeScript (Streamable HTTP, SSE) | **ĐẠT** (S03, 2/2): `initialize` bằng Bearer; SDK Python chính thức kết nối, liệt kê 7 tool, gọi `server_info`. Chỉ hai client (HTTP thô + SDK), không phải nền tảng AI | S03 |
| 4 | MCP initialize | `ProtocolTest.initializeAdvertisesServerInfoToolsAndInstructions`, `olderClientsGetTheirOwnProtocolVersionAndUnknownOnesGetOurs`, `modernStatelessEraWorksWithoutASession` | **ĐẠT** (S04, 1/1): phiên bản giao thức, `serverInfo` và khả năng `tools` | S04 |
| 5 | tools/list | `ProtocolTest.toolListComesFromTheLiveRegistryAndFollowsThePolicy`, `listedToolsCarrySchemasAndTheApprovalArgumentOnlyWhereNeeded`; `ToolLogicTest` (định nghĩa tool, chú thích `readOnlyHint`...) | **ĐẠT** (S05, 3/3): đúng 7 tool nhóm `read`, đều có `inputSchema` và `readOnlyHint=true` | S05 |
| 6 | tools/call | `ProtocolTest.toolsRunOnTheGameThreadAndReturnRealResults`, `badArgumentsAreRejectedBeforeTheToolRuns`, `ApprovalTest` (9), `ToolLogicTest` (32, phần logic không cần Bukkit) | **ĐẠT** (S06, 21/21): dữ liệu thật của Paper đối chiếu với lệnh của chính server (`list`, `execute if block`, `time query`); luồng phê duyệt `set_time`; lỗi không làm sập; `run_command` bị từ chối. Chỉ nhóm `read` + `set_time`; **chưa** `set_block`, `fill_blocks`, `set_weather`, nhóm `player` | S06 |
| 7 | Xác thực Token | `GatewayAuthTest.correctTokenAndEndpointAreAccepted`, `bearerSchemeIsCaseInsensitiveButTheTokenIsNot`; E2E "authentication" (6 + 6) và `endpoint-secret` (10); `RotationTest.bothModeNeedsTheTokenAndTheEndpoint` | **ĐẠT** (S07, 2/2) | S07 |
| 8 | Token sai | `GatewayAuthTest.missingWrongTokenAndWrongEndpointAreRefused`, `repeatedWrongTokensLockTheAddressOutEvenForTheRightToken`, `guessingEndpointIdsIsCountedAndLocksTheGuesserOut`, `requestsWithoutAnyCredentialDoNotCountAsGuesses`, `lockoutFollowsTheForwardedClientOnlyBehindATrustedProxy`, `aForgedForwardedForHeaderIsIgnoredWithoutATrustedProxy` | **ĐẠT** (S08, 7/7): 401/404/429 đúng, khóa địa chỉ không ảnh hưởng client khác. Chưa thử sau reverse proxy thật | S08 |
| 9 | Regenerate Token | `RotationTest.regenerateAllKillsOldTokenEndpointSessionsAndStreams`, `regenerateTokenKeepsTheEndpointButKillsTheOldToken`, `regenerateEndpointMovesTheUrlButKeepsTheToken`, `aFailedWriteLeavesTheOldCredentialsActive`, `aRequestThatStartedUnderOldCredentialsIsDiscarded`; E2E regenerate (15 + 10 + 8 và TS 10 + 10) | **ĐẠT** (S09, 11/11): `all`, `token`, `endpoint` qua console; credentials mới dùng được; `credentials.json` không chứa token. Chưa thử người chơi gõ lệnh trong game (phần hiển thị bấm-để-sao-chép) | S09 |
| 10 | Thu hồi Token cũ | `RotationTest.revokeRefusesEverythingUntilNewCredentialsAreCreated`; E2E revoke | **ĐẠT** (S10, 8/8): cả `regenerate` (3 kiểu) lẫn `revoke all` làm credentials cũ bị từ chối ngay | S10 |
| 11 | Token cũ không thể kết nối lại | `RotationTest.aRevokedTokenStaysRevokedAfterARestart`, `aRevokedEndpointStaysGoneAfterARestart`; E2E "old token + old endpoint → 4xx", "old token + new endpoint → 401", SDK không kết nối được bằng credentials cũ | **ĐẠT** (S11, 3/3): kể cả SDK chính thức; 4 bộ credentials cũ vẫn chết sau khi khởi động lại cả server | S11 |
| 12 | Ngắt session cũ | `RotationTest.regenerateAllKillsOldTokenEndpointSessionsAndStreams`; E2E "regenerate chỉ token cắt phiên đang mở" (10): máy khách Streamable HTTP, SSE và SDK đã xác thực đều bị cắt | **ĐẠT** (S12, 6/6): luồng SSE đang mở bị server đóng; session ID cũ chết dù gửi kèm credentials mới hợp lệ; `umcp sessions` không còn client cũ | S12 |
| 13 | Khởi động lại server | `PersistenceTest.restartKeepsTheTokenAndEndpointButNotTheSessions`, `regeneratedCredentialsArePersistedAcrossRestarts`; E2E restart (8 + 3). Lưu ý: khởi động lại **gateway**, không phải server Minecraft | **ĐẠT** (S13, 9/9): `stop` thoát 0, plugin `Disabling`, cổng đóng; khởi động lại: cùng token + endpoint, phiên cũ mất | S13 |
| 14 | Dữ liệu cấu hình được lưu | `PersistenceTest` (10), `ConfigFileTest` (11), `ConfigCheckTest` (11), `AtomicWriteTest` (10: ghi nguyên tử, giữ quyền tệp), `MiniYamlTest` (8) | **ĐẠT** (S14, 8/8): `config.yml` mẫu được ghi lần đầu; sửa tay + `umcp restart` có hiệu lực; `server.port` đổi vẫn giữ sau khởi động lại; credentials nạp từ đĩa. Việc `/umcp chat ...` ghi lại `config.yml` có giữ chú thích: **chưa** thử | S14 |
| 15 | Server không treo khi AI gọi tools | `ConcurrencyTest.slowToolCallsDoNotStallTheGameThread`, `aStalledMainThreadTimesOutAndTheGatewayStaysResponsive`, `aFloodOfAnonymousRequestsDoesNotBreakTheServer`; `GameThreadTest` (8) — tất cả với **luồng chính giả**, chưa với vòng lặp tick 20 TPS thật | **ĐẠT** (S15, 5/5): 10 client × 20 lần gọi trong 1,2 giây: thành công 200, bận 0, lỗi 0; console trả lời < 0,3 giây; watchdog không kích hoạt; TPS 20,02 sau tải. Máy CI không người chơi; X01 chưa chạy | S15, X01 |
| 16 | Nhiều AI client (nếu có môi trường) | `ConcurrencyTest.manyClientsAtOnceEachKeepTheirOwnSession`, `sseStreamsPerAddressAreCapped`; E2E 8 client song song; hai SDK chính thức độc lập | **ĐẠT** (S16, 3/3): 8 client song song, mỗi client một phiên, không lẫn câu trả lời, `umcp sessions` liệt kê đủ. Là 8 client thô + SDK chính thức, **không** phải nhiều nền tảng AI | S16 |

## 4. 12 mục kiểm thử AI Chat (mục 13 của đặc tả)

| # | Mục | Bằng chứng mô phỏng đã có | Thật |
|---|---|---|---|
| 1 | Người chơi vào server | Không mô phỏng được | **Chưa** |
| 2 | Gõ `@ai` | `ChatUnitTests.extractPromptKnowsWhatIsAndIsNotATrigger`, `thePrefixMustBeOneWord` (nhận diện từ khóa) | **Chưa** (bộ lắng nghe `AsyncChatEvent` chưa chạy trên Paper) |
| 3 | Plugin nhận được tin nhắn | `ChatServiceTest.aPlainAnswerReachesThePlayerWithMarkdownRemovedAndBecomesHistory` (từ điểm vào của lõi) | **Chưa** |
| 4 | Provider nhận được yêu cầu | `ProviderWireTest` (28): dạng yêu cầu/phản hồi của bộ chuyển đổi OpenAI, Anthropic, Gemini **theo tài liệu chính thức**, với máy chủ HTTP giả | **Chưa** (chưa có lần gọi dịch vụ thật) |
| 5 | AI thật trả lời | — | **Chưa** (cần khóa API và gọi dịch vụ thật) |
| 6 | AI gọi MCP Tools | `ChatServiceTest.toolCallsGoThroughTheRealEngineAndRunOnTheGameThread`, `toolResultsAreHandedBackWithTheCallId`, `groupsDisabledOnTheServerAreNeverOfferedAndNeverRunEvenIfTheModelAsks` | **Chưa** (với tool Minecraft thật) |
| 7 | Server thực thi | `aHighImpactToolRunsAtOnceWithoutAnyAdminApproval` (luồng thực thi trực tiếp, không Admin Approval) | **Chưa** |
| 8 | Kết quả quay lại chat | `ChatUnitTests` (định dạng, bỏ Markdown, che bí mật, ngắt dòng dài) | **Chưa** (với chat thật của Paper) |
| 9 | Hội thoại nhiều lượt | `historyIsPrivatePerPlayerAndClearingOnlyAffectsTheCaller`, `historyIsBoundedAndExpiresWhenIdle` | **Chưa** (với AI thật) |
| 10 | Đổi provider | `statusAndProbeReportTheRealConfiguration` | **Chưa** (`/umcp chat provider` và việc ghi `config.yml` trên Paper) |
| 11 | Phân quyền người chơi | `whatThePlayerMayNotUseStaysBlockedAndNeverRuns`, `theAllowedGroupsSettingStillNarrowsWhatTheAiMayUse`, `theConsoleGroupIsNeverAvailableFromChatWhateverTheConfigSays`; `AdapterLogicTest` (giao ba lớp quyền) | **Chưa** (quyền Bukkit thật, LuckPerms) |
| 12 | Hiệu năng server | `ChatServiceTest.theGameThreadStaysResponsiveWhileChatRequestsRun`, `manyPlayersAtOnceGetTheirOwnAnswersWithoutMixups` | **Chưa** |

Kiểm thử thật cho mục này cần một client Minecraft đăng nhập vào server (và, cho mục 5, một khóa API do chính bạn tự cấp) —
nên script `e2e_paper_server.py` **không** gồm AI Chat. Danh sách kiểm thử thủ công ở mục 7.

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

## 6. Script kiểm thử Paper thật (đã chạy một lần trên Paper 1.21.11: 113/113)

`scripts/e2e/e2e_paper_server.py` tải một server Paper, nạp JAR, rồi chạy các bước dưới đây qua HTTP thật và console
thật của server. Mỗi lệnh dành cho client lỗi dùng một địa chỉ `X-Forwarded-For` giả riêng (cấu hình mẫu tin cậy địa chỉ
loopback như proxy) để khóa tạm thời không chạm vào client tốt.

| Mục | Kiểm tra chính |
|---|---|
| S01 | Paper in `Enabling UniversalMinecraftMCP`, không lỗi nạp; `plugins` thấy plugin; cổng MCP nghe; `/umcp test` không có dòng FAIL; JAR có `plugin.yml`, `config.yml`, lớp `UmcpPlugin` và `UmcpCore`, và **không** gói sẵn lớp Paper/Bukkit |
| S02 | `/umcp export` từ console ra `connection-info.txt` (quyền 600); token đúng dạng `umcp_` + 43 ký tự; endpoint 24 ký tự; `credentials.json` **không** chứa token; `/umcp credentials` trên console không in token/endpoint; không token hay endpoint nào xuất hiện trong console hoặc bất kỳ file log nào của cả lần chạy |
| S03-S04 | `initialize` bằng Bearer token; phiên bản giao thức, `serverInfo`, khả năng `tools`; SDK Python chính thức kết nối, liệt kê và gọi `server_info` |
| S05 | `tools/list` với `config.yml` mẫu: **đúng 7 tool** nhóm `read`, đều có `inputSchema` và `readOnlyHint=true` |
| S06 | Dữ liệu thật, đối chiếu với **chính lệnh của server**: `server_info` khớp phiên bản trong log khởi động; `list_players` khớp `list`; `get_block` ở đáy thế giới ra `minecraft:bedrock` và khớp `execute if block` của server; `get_highest_block`, `scan_area`; lỗi (người chơi offline, tham số sai, tool lạ, tool nhóm đang tắt) là lỗi tool chứ không phải sập; luồng phê duyệt của gateway ngoài cho `set_time` (không chạy ở lần gọi đầu, `/umcp pending`, `/umcp confirm`, chạy đúng một lần, kết quả khớp `time query daytime`); `run_command` bị từ chối |
| S07-S08 | token đúng được nhận (Bearer viết thường cũng được); không có/sai/cắt ngắn token → 401 kèm `WWW-Authenticate`; endpoint sai → 404; token trong query string không được coi là xác thực; sai liên tục thì địa chỉ đó bị khóa (429) mà client khác không ảnh hưởng |
| S09-S12 | `/umcp regenerate all|token|endpoint confirm` và `/umcp revoke all confirm` qua console; token/endpoint mới dùng được, cũ bị từ chối (cả trộn cũ-mới); **session ID cũ chết dù gửi kèm credentials mới hợp lệ**; luồng SSE đang mở bị server đóng; `/umcp sessions` không còn thấy client cũ; `credentials.json` không chứa token nào |
| S13-S14 | sửa `config.yml` + `/umcp restart` (tool nhóm `world` xuất hiện); dừng hẳn Paper (mã thoát 0, plugin `Disabling`, cổng đóng, luồng SSE kết thúc), đổi `server.port`, khởi động lại: cùng token + endpoint còn dùng được, credentials nạp từ đĩa (file không đổi), mọi credentials cũ vẫn chết, không còn `connection-info.txt` |
| S15 | 10 client x 20 lần gọi (`scan_area`, `get_block`...) trong khi console bị hỏi liên tục: mọi lệnh gọi quay về (không timeout/reset), phần lớn thành công, console luôn trả lời < 15 giây, watchdog của Paper không kích hoạt, server vẫn bình thường sau đó |
| S16 | 8 client song song mỗi client một phiên riêng, câu trả lời không lẫn nhau, `/umcp sessions` liệt kê đủ |
| X01 | (tùy chọn) `pause-when-empty-seconds=10`: tool còn được phục vụ khi server trống người? Chỉ thông tin, không quyết định mã thoát |

Nó **không** thay được bạn ở những chỗ cần con người: chat `@ai` trong game, giao diện Claude/ChatGPT/Gemini thật, hành vi của
reverse proxy/TLS thật.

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

**B. 12 mục AI Chat** (cần khóa API của chính bạn đặt qua biến môi trường, `chat.enabled: true`, một provider có `model`)

1. Một tài khoản vào server. 2. Gõ `@ai xin chào`. 3. Console/audit có `chat.request` (không có nội dung tin nhắn).
4. `/umcp chat status` báo provider nhận kết nối. 5. AI trả lời thật trong chat. 6. Hỏi "ai đang online?": AI gọi tool
đọc. 7. Hỏi AI làm việc cần quyền (ví dụ đổi thời gian) với tài khoản có `umcp.chat.tools.world`: thực thi ngay, không cần
admin; thử với tài khoản **không** có quyền: bị từ chối. 8. Kết quả hiện trong chat đúng chế độ `reply-mode`. 9. Hỏi tiếp một
câu dựa trên câu trước. 10. `/umcp chat provider <id>` đổi nhà cung cấp, rồi hỏi lại. 11. Hai tài khoản với quyền khác nhau;
`/umcp chat clear` chỉ xóa lịch sử của chính mình. 12. Trong lúc chat, `/tps` không tụt.

## 8. Điểm mù đã biết

- Mã Paper **biên dịch được** với `paper-api` thật và **đã chạy trên Paper 1.21.11** cho các đường mã mà S01-S16 đi qua (mục
  2.3). Những chỗ gọi Bukkit/Paper chưa ai chạm tới: các tool nhóm ghi ngoài `set_time`, nhóm `player`, quyền của người chơi
  thật, hoàn thành lệnh bằng Tab, bộ lắng nghe chat. `paper-api` là bản SNAPSHOT nên kết quả biên dịch có thể đổi theo thời gian.
- Maven/Surefire đã chạy trên CI và nhặt đúng các lớp test (194 + 122), nhưng chỉ trên Linux với Temurin 21; Windows và các
  JDK khác chưa thử.
- Hành vi bộ lắng nghe chat (`@ai` bị hủy sự kiện ở mức ưu tiên thấp nhất; plugin khác có thấy không) chưa kiểm chứng.
- TPS dưới tải: đã đo trên một máy CI trống (20,02 sau 200 lần gọi tool); chưa đo trên server đông người hay phần cứng thật.
  Các test "không treo" ở mục 2.1/2.2 dùng luồng chính giả; chỉ S15 dùng luồng chính thật.
- Lớp TLS tích hợp sẵn, hành vi sau reverse proxy thật (`trusted-proxies`), SSE bị kẹt khi máy khách không đọc: chưa thử.
- Việc `/umcp chat on|off|provider` ghi `config.yml` có giữ chú thích hay không: chưa biết (Bukkit); luôn sao lưu trước.
- Paper 26.x: **biên dịch được** với `paper-api` 26.4.1.build.77-alpha (CI, 20-12-2026, 194 + 122 test đơn vị xanh) nhưng chưa
  biết server 26.x có nạp và chạy được không. Chỉ Paper 1.21.11 build 133 đã chạy plugin này (log của Paper báo bản này
  "cũ hơn bản ổn định mới nhất 6 bản", bản mới nhất lúc đó là 26.3).
- `pause-when-empty-seconds` bật: chưa biết tool có chạy khi server trống (tài liệu Paper cảnh báo tính năng này không
  tương thích với những gì plugin mong đợi và để tắt theo mặc định).
- Dạng yêu cầu/phản hồi của OpenAI, Anthropic, Gemini lấy từ tài liệu chính thức, chưa lần nào gọi dịch vụ thật.
- Test dùng `MapConfigSource` khác `BukkitConfigSource` ở chỗ `getStringList` không nhận chuỗi đơn: một chênh lệch đã biết
  giữa bản giả và bản thật.
