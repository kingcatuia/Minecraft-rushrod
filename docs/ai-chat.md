# AI Chat trong game (`@ai`)

Người chơi gõ `@ai <câu hỏi>` trong chat Minecraft; plugin gửi câu hỏi cho nhà cung cấp AI bạn chọn; AI có thể gọi các công cụ Minecraft của plugin (đọc thông tin, và, nếu bạn cho phép, thao tác); kết quả quay về chat.

```
Người chơi -> chat Minecraft -> plugin UMCP -> nhà cung cấp AI -> công cụ MCP -> server Minecraft -> chat
```

Không có tài khoản hay bot AI nào đăng nhập server: AI chỉ "nói" qua plugin.

> **Trạng thái kiểm thử.** Phần lõi (vòng lặp gọi công cụ, lịch sử, giới hạn, quyền, định dạng chat, bộ chuyển đổi nhà cung cấp) có test tự động với AI giả lập theo kịch bản và máy chủ HTTP giả lập. Ngày 22 và 23-12-2026, **11 trên 12 mục** của bảng ở cuối tài liệu đã chạy trên **server Paper 1.21.11 thật** (171 kiểm tra, 0 lỗi): client Minecraft do script điều khiển tự gõ `@ai` và lệnh `/umcp`, còn nhà cung cấp AI là **máy chủ giả lập**. **Chưa có lần nào gọi dịch vụ AI thật** (OpenAI, Anthropic, Google): mục 5 ("AI thật trả lời") chưa chạy. Plugin không tuyên bố tương thích với nhà cung cấp nào cho đến khi bạn thử thật. Bảng kiểm thử ở cuối tài liệu.

## 1. Hai kết nối khác nhau

| | Endpoint URL + Access Token | Khóa API của nhà cung cấp AI |
|---|---|---|
| Hướng | AI bên ngoài gọi **vào** server của bạn | Plugin gọi **ra** dịch vụ AI |
| Dùng cho | Claude, ChatGPT, Gemini... kết nối MCP | AI Chat trong game |
| Ở đâu | `/umcp credentials`; chỉ lưu bản băm | Biến môi trường (khuyến nghị) hoặc `config.yml` |
| Gửi cho nhà cung cấp AI? | **Không bao giờ** | Có, chỉ tới địa chỉ của chính nhà cung cấp đó |

`/umcp regenerate` không ảnh hưởng AI Chat, và AI Chat không dùng Endpoint/Token (nó gọi công cụ ngay trong plugin).

## 2. Bật AI Chat

AI Chat **mặc định tắt**.

1. **Chọn nhà cung cấp** và điền trong `config.yml` (mục `chat.providers`). Plugin có ba mẫu: `anthropic`, `openai`, `gemini` (và một ví dụ `openai-compatible` cho máy chủ AI cục bộ, đang để chú thích). Với mỗi mẫu:
   - `model`: **bạn phải điền**. Plugin cố ý không ghi sẵn tên model vì tên model đổi theo thời gian; xem tên hiện hành trong tài liệu của nhà cung cấp. Để trống thì plugin báo "model is not set".
   - `api-key-env`: tên biến môi trường chứa khóa API (`ANTHROPIC_API_KEY`, `OPENAI_API_KEY`, `GEMINI_API_KEY` theo mẫu).
2. **Đặt khóa API vào biến môi trường của tiến trình server** (qua systemd `Environment=`, Docker `-e`, hoặc bảng điều khiển hosting). Không dán khóa vào chat hay vào tài liệu. Nếu hosting không cho đặt biến môi trường, cách cuối là điền `api-key:` trong `config.yml` (plugin sẽ cảnh báo) và `chmod 600` file đó.
3. `chat.provider: "<id>"` (ví dụ `"anthropic"`), rồi `/umcp restart`. Hoặc dùng lệnh `/umcp chat provider <id>` (plugin ghi lại `config.yml`).
4. `/umcp chat on` (cũng ghi `config.yml`; hoặc đặt `chat.enabled: true`). Sao lưu `config.yml` trước khi dùng các lệnh ghi file.
5. `/umcp chat status`: hiện trạng thái và **kiểm tra kết nối thật** tới nhà cung cấp bằng một yêu cầu liệt kê model (không sinh văn bản, nhưng có gửi khóa API tới nhà cung cấp, đúng mục đích).
6. **Cấp quyền cho người chơi** (xem mục 4). Mặc định `umcp.chat.use` chỉ dành cho OP, nghĩa là cho đến khi bạn cấp quyền, chỉ OP gõ `@ai` được.

Trợ giúp: khi chưa sẵn sàng, người chơi chỉ thấy "AI chat chưa được cài đặt. Hãy hỏi admin."; admin thấy lý do cụ thể (ví dụ thiếu khóa hay chưa điền model).

## 3. Người chơi dùng thế nào

- Gõ vào chat: `@ai bây giờ mấy giờ trong game?`. Từ khóa (`chat.prefix`, mặc định `@ai`) không phân biệt hoa thường và phải đứng đầu tin, theo sau là dấu cách, dấu phẩy hoặc dấu hai chấm (`@ai, ...` và `@ai: ...` cũng được; `@aix` thì không).
- Tin nhắn **không** bắt đầu bằng từ khóa là chat bình thường, plugin không động tới. Khi AI Chat tắt, `@ai` cũng chỉ là chữ thường.
- Tin `@ai` bị hủy khỏi chat chung nên người khác không thấy. Mặc định (`reply-mode: private`) chỉ người hỏi thấy câu trả lời; `public` thì cả server thấy. Plugin hiện lại câu hỏi cho người hỏi (`echo-prompt`).
- Trong lúc chờ, plugin báo "AI đang xử lý / đang suy nghĩ / đang chạy tool ..." (`display.show-progress`), cuối cùng liệt kê tool đã dùng. Câu trả lời dài được ngắt dòng và rút gọn (`display.max-line-chars`, `max-lines`) để không làm tràn khung chat; định dạng markdown bị bỏ vì khung chat Minecraft không hiển thị được.
- Mỗi người có hội thoại riêng, nhiều lượt (mặc định nhớ 8 lượt gần nhất). `/umcp chat` xem tình trạng của mình, `/umcp chat clear` xóa hội thoại của mình.
- Mỗi lúc chỉ một yêu cầu cho mỗi người; có giãn cách (mặc định 3 giây), giới hạn số câu mỗi phút (6) và số yêu cầu đồng thời trên toàn server (4).

## 4. Ai được làm gì: ba lớp giới hạn

AI Chat **thực thi công cụ ngay** khi yêu cầu hợp lệ: **không có bước admin duyệt**, không có hàng đợi, không có trạng thái chờ duyệt (cơ chế phê duyệt đã được gỡ khỏi AI Chat theo yêu cầu của chủ dự án). Quyền hạn của AI vì vậy hoàn toàn do ba lớp giới hạn sau, và AI chỉ làm được phần **giao** của cả ba:

| Lớp | Cấu hình | Ý nghĩa |
|---|---|---|
| 1. Nhóm tool bật trên server | `tools.groups.<nhóm>.enabled` | Mặc định chỉ `read` bật. Nhóm tắt thì AI không thấy và không gọi được tool của nhóm đó, dù model có đòi |
| 2. Nhóm tool dành cho AI Chat | `chat.allowed-groups` (mặc định `read`, `chat`, `player`, `world`) | `console` không bao giờ dùng được từ AI Chat, bất kể cấu hình |
| 3. Quyền của từng người chơi | `umcp.chat.tools.<nhóm>` | Quyền được chốt **tại thời điểm gửi câu hỏi**: rút quyền giữa chừng không đổi gì với yêu cầu đang chạy, cấp thêm quyền cũng không mở rộng nó |

Quyền mặc định:

| Quyền | Mặc định | Cho phép AI (khi người hỏi có quyền này) |
|---|---|---|
| `umcp.chat.use` | OP | Gõ `@ai` |
| `umcp.chat.admin` | OP | Quản trị AI Chat (`/umcp chat on/off/provider/status`, xóa hội thoại người khác) |
| `umcp.chat.tools.read` | **mọi người** | Công cụ chỉ đọc: thông tin server, người chơi, thế giới, block |
| `umcp.chat.tools.chat` | OP | Gửi tin nhắn / thông báo |
| `umcp.chat.tools.player` | OP | Dịch chuyển, đổi chế độ chơi, đưa vật phẩm, **kick** người chơi |
| `umcp.chat.tools.world` | OP | Đổi thời gian, thời tiết, đặt/lấp block |
| `umcp.chat.tools.admin` | OP | Công cụ đọc dành cho admin (danh sách plugin) |

Ví dụ cấp quyền bằng LuckPerms (lệnh của LuckPerms, không phải của plugin này): `/lp group default permission set umcp.chat.use true`. Chỉ cấp `umcp.chat.tools.player` và `umcp.chat.tools.world` cho người bạn tin tưởng.

Những thứ **vẫn giữ nguyên** dù không có bước duyệt: giới hạn từng công cụ (`tools.limits`: số block mỗi lần fill, số lượng vật phẩm, bán kính quét...), danh sách block/vật phẩm cấm (mặc định chặn command block, structure block, jigsaw...), giới hạn tần suất gọi tool (`tools.calls-per-minute`), thời gian chờ trên luồng chính (`tools.timeout-ms`), và nhật ký kiểm toán. AI không có công cụ nào để đổi cấu hình server, token hay endpoint (không có công cụ như vậy trong 19 công cụ), và lời nhắc hệ thống cũng dặn AI không biết và không đổi được các thứ đó. **Bảo đảm thực sự là việc plugin không cung cấp công cụ đó**, không phải lời dặn.

Rủi ro còn lại, cần biết:

- AI có thể hiểu sai hoặc bị dụ ("prompt injection" qua tên người chơi, nội dung đọc được từ thế giới). Lời nhắc hệ thống dặn coi dữ liệu từ tool là dữ liệu, nhưng đó chỉ là lời dặn. Vì vậy chỉ bật nhóm ghi cho người bạn tin.
- Công cụ đặt block (`set_block`, `fill_blocks`) ghi thẳng vào thế giới và **không đi qua plugin bảo vệ vùng** (WorldGuard...). Người có `umcp.chat.tools.world` có thể làm AI sửa cả vùng được bảo vệ.
- `kick_player` là hành động có thật. Hãy cân nhắc trước khi cấp `umcp.chat.tools.player`.

## 5. Giới hạn và hiệu năng

| Cấu hình (`chat.limits`...) | Mặc định | Ý nghĩa |
|---|---|---|
| `cooldown-seconds` | 3 | Giãn cách giữa hai câu của một người |
| `requests-per-minute` | 6 | Số câu mỗi phút của một người (0 = không giới hạn) |
| `max-concurrent-requests` | 4 | Số yêu cầu AI chạy đồng thời trên toàn server |
| `max-prompt-chars` | 500 | Độ dài tối đa của câu hỏi |
| `max-steps` | 8 | Số vòng "AI gọi tool, nhận kết quả" tối đa cho một câu hỏi |
| `max-output-tokens` | 1024 | Giới hạn độ dài câu trả lời |
| `request-timeout-seconds` / `total-timeout-seconds` | 60 / 120 | Thời gian chờ mỗi lần gọi nhà cung cấp / tổng cho một câu hỏi |
| `max-tool-result-chars` | 6000 | Kết quả tool dài hơn bị cắt trước khi gửi cho AI |
| `history.max-turns` / `max-chars` / `idle-minutes` | 8 / 8000 / 30 | Giới hạn lịch sử mỗi người |
| `history.clear-on-quit` | true | Xóa hội thoại khi người chơi thoát |

Mỗi câu hỏi tốn tiền/hạn mức API ở nhà cung cấp của bạn. Các giới hạn trên chỉ giảm chứ không loại bỏ được chi phí; hãy đặt hạn mức chi tiêu ở phía nhà cung cấp.

Thiết kế không chặn server: yêu cầu mạng tới nhà cung cấp chạy ở luồng riêng (không bao giờ ở luồng chính); chỉ phần đọc/ghi thế giới của công cụ được chuyển về luồng chính, có thời gian chờ. Người chơi thoát giữa chừng thì yêu cầu bị hủy và không gửi gì. Hiệu năng trên server thật **chưa được đo**.

## 6. Quyền riêng tư: cái gì rời khỏi server

Gửi tới nhà cung cấp AI bạn chọn:

- Lời nhắc hệ thống (có **tên người chơi** đã làm sạch và ghi chú `system-prompt-extra` của bạn).
- Câu hỏi hiện tại và các lượt hỏi-đáp trước (chỉ văn bản; không lưu kết quả tool hay thông tin xác thực trong lịch sử).
- Danh sách tool khả dụng cho người hỏi (tên, mô tả, lược đồ tham số).
- Kết quả tool (đã lọc chuỗi giống token/khóa API và mã endpoint bí mật, và bị cắt theo `max-tool-result-chars`): có thể chứa tên người chơi, tọa độ, danh sách block, tên plugin...

**Không bao giờ gửi:** Access Token MCP; mã endpoint bí mật; khóa API của nhà cung cấp khác. Khóa API chỉ được gửi tới đúng địa chỉ nhà cung cấp của nó; plugin không theo chuyển hướng (redirect), và chỉ chấp nhận `http://` cho địa chỉ loopback.

Hệ quả: hãy cho người chơi biết tin `@ai` được gửi tới một dịch vụ bên thứ ba; chính sách dữ liệu của nhà cung cấp áp dụng. `audit.log` ghi `chat.request` (tên người chơi, nhà cung cấp, **độ dài** câu hỏi, không ghi nội dung câu hỏi) và `tool.call` (tên tool, nhóm, nguồn `chat:<tên>`, tham số rút gọn).

Cấu hình `chat.listener-priority` (mặc định `LOWEST`) quyết định plugin hủy tin `@ai` sớm đến đâu. Plugin khác (nhật ký chat, cầu nối Discord) có thể vẫn thấy tin nếu chúng không bỏ qua tin đã hủy; việc này phụ thuộc từng plugin và chưa được kiểm chứng.

## 7. Nhà cung cấp

| `type` | API được dùng (theo tài liệu chính thức; chỉ thử với máy chủ giả lập) | Địa chỉ mặc định |
|---|---|---|
| `anthropic` | Messages API (`/v1/messages`) | `https://api.anthropic.com` |
| `openai` | Responses API | `https://api.openai.com/v1` |
| `gemini` | `generateContent` | `https://generativelanguage.googleapis.com/v1beta` |
| `openai-compatible` | Chat Completions (cho máy chủ AI cục bộ hoặc dịch vụ tương thích) | do bạn đặt; `http://` chỉ cho loopback |

Thêm nhà cung cấp mới về sau chỉ cần một bộ chuyển đổi (adapter) mới theo giao diện `AiProvider`; phần còn lại của AI Chat không đổi. Đổi nhà cung cấp đang dùng: `/umcp chat provider <id>`.

Không có nhà cung cấp nào được tuyên bố là "đã hỗ trợ": các bộ chuyển đổi chỉ được kiểm tra xem yêu cầu gửi đi có đúng hình dạng mà tài liệu mô tả và xử lý phản hồi mô phỏng ra sao.

## 8. Thông báo thường gặp

| Người chơi thấy | Nguyên nhân / việc cần làm |
|---|---|
| "Bạn không có quyền nói chuyện với AI (permission umcp.chat.use)" | Cấp `umcp.chat.use` |
| "AI chat chưa được cài đặt. Hãy hỏi admin." | Thiếu provider, model hoặc khóa API: admin chạy `/umcp chat status` |
| "AI chat không dùng được khi dịch vụ MCP chưa chạy" | Dịch vụ MCP đang lỗi: xem `/umcp status`, log |
| "Hãy đợi câu trả lời trước đã" / "Vui lòng đợi N giây" / "Bạn hỏi quá nhanh" | Giãn cách, giới hạn mỗi phút |
| "AI đang bận" | Đạt `max-concurrent-requests` |
| "AI cần quá nhiều bước nên đã bị dừng" / "Yêu cầu quá lâu nên đã bị hủy" | `max-steps` hoặc `total-timeout-seconds` |
| "Dịch vụ AI từ chối trả lời nội dung này" | Nhà cung cấp chặn nội dung |
| "AI chat bị cấu hình sai. Hãy báo admin." | Khóa API sai/hết hạn, sai model hoặc địa chỉ: xem log và `/umcp chat status` |

## 9. Bảng kiểm thử (12 mục của đặc tả mục 13)

"Mô phỏng" nghĩa là chạy tự động với AI giả lập theo kịch bản, máy chủ HTTP giả lập, luồng chính giả, không phải server hay dịch vụ AI
thật. "Paper thật" là các lần chạy ngày 22 và 23-12-2026 trên Paper 1.21.11 (job `paper-chat-test`): server thật, client Minecraft thật do script
(mineflayer) điều khiển, nhưng nhà cung cấp AI vẫn là **máy chủ giả lập**. "AI thật" là một dịch vụ OpenAI, Anthropic hay Google thật.

| # | Mục | Mô phỏng | Paper thật + AI giả lập | AI thật |
|---|---|---|---|---|
| 1 | Người chơi vào server | Không áp dụng | **Đạt** (client do script điều khiển, chưa phải người) | Không áp dụng |
| 2 | Gõ `@ai` | Nhận diện từ khóa: có test | **Đạt**: chat công khai không lộ dòng `@ai`, người hỏi chỉ nhận bản lặp riêng | Không áp dụng |
| 3 | Plugin nhận được | Dùng bộ nhận giả: có | **Đạt**: `audit.log` ghi `chat.request` (không có nội dung câu hỏi) | Không áp dụng |
| 4 | Nhà cung cấp nhận yêu cầu | Máy chủ giả: kiểm tra hình dạng yêu cầu theo tài liệu từng nhà cung cấp | **Đạt**: đúng khóa, model, tin nhắn, danh sách công cụ; không lộ token, endpoint, khóa API | **Chưa** (chưa gọi dịch vụ thật nào) |
| 5 | AI trả lời thật | AI giả theo kịch bản | **Không chạy** (cần dịch vụ thật) | **Chưa** |
| 6 | AI gọi công cụ MCP | Qua bộ máy MCP thật với tool thử `test_*` | **Đạt** với công cụ Minecraft thật: mọi công cụ AI được phép dùng (18 công cụ; `run_command` không bao giờ được đưa cho AI); hiệu quả được đối chiếu bằng lệnh của server | **Chưa** (mô hình thật có gọi đúng không) |
| 7 | Server thực thi | Luồng chính giả | **Đạt**: thời gian, khối, thời tiết, chế độ chơi, kho đồ, vị trí, chat và cả việc kick đều đổi trên server thật, đối chiếu bằng lệnh của server hoặc bằng client của người chơi khác | Không áp dụng |
| 8 | Kết quả về chat | Bộ nhận giả | **Đạt** | Không áp dụng |
| 9 | Hội thoại nhiều lượt | Có test (riêng từng người, giới hạn, hết hạn) | **Đạt** | **Chưa** (với mô hình thật) |
| 10 | Đổi nhà cung cấp | Trạng thái và kiểm tra kết nối: có test | **Đạt**: cả bốn dạng yêu cầu, `/umcp chat provider` ghi `config.yml`, còn nguyên sau khởi động lại | **Chưa** |
| 11 | Phân quyền người chơi | Logic giao ba lớp: có test | **Đạt** với OP, người chơi thường và `permissions.yml`; chưa thử LuckPerms | Không áp dụng |
| 12 | Hiệu năng server | Luồng chính giả vẫn phản hồi khi nhiều yêu cầu chạy | **Đạt**: TPS 20,0 với 7 client và 3 yêu cầu đồng thời; chỉ có máy CI nhỏ, chưa thử server đông người | Không áp dụng |

Chi tiết, giới hạn và cách chạy lại: [bao-cao-kiem-thu.md](bao-cao-kiem-thu.md) (mục 2.4 và 4).
