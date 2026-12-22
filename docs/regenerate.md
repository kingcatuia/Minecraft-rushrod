# `/umcp regenerate` và `/umcp revoke`

> **Trạng thái kiểm thử:** hành vi của lõi (tạo thông tin mới, vô hiệu thông tin cũ, cắt phiên, lưu bền) đã được kiểm thử tự động bằng test đơn vị, bằng SDK MCP chính thức (Python và TypeScript) kết nối thật tới cổng HTTP của lõi, và bằng kiểm tra đột biến. Trên **server Paper 1.21.11 thật** (CI, 21-12-2026), `/umcp regenerate all|token|endpoint confirm` và `/umcp revoke all confirm` đã chạy qua console (mục S09-S12 của báo cáo): credentials cũ bị từ chối ngay, session và luồng SSE đang mở bị cắt. Ngày 22-12-2026, một người chơi thường gõ `/umcp regenerate confirm` hay `/umcp revoke confirm` bị từ chối và `credentials.json` không đổi. **Chưa chạy** khi do một OP gõ trong game. Xem [bao-cao-kiem-thu.md](bao-cao-kiem-thu.md).

## 1. Cú pháp

```
/umcp regenerate [token|endpoint|all] [confirm]
/umcp revoke     [token|endpoint|all] [confirm]
```

- Bỏ trống phạm vi nghĩa là `all`.
- Quyền cần có: `umcp.admin.credentials` (mặc định OP). Người không có quyền không thấy lệnh trong trợ giúp và bị từ chối khi gõ.
- Khi `commands.confirm-destructive: true` (mặc định) bạn phải thêm chữ `confirm` ở cuối, ví dụ `/umcp regenerate all confirm`. Gõ thiếu thì plugin chỉ nhắc, chưa đổi gì.

| Phạm vi | `regenerate` | `revoke` |
|---|---|---|
| `token` | Tạo token mới; endpoint giữ nguyên | Tắt token (mọi request bị từ chối cho đến khi tạo token mới) |
| `endpoint` | Tạo endpoint ngẫu nhiên mới (chế độ `dynamic`); token giữ nguyên. Ở chế độ `fixed` báo lỗi vì endpoint không đổi được | Tắt endpoint |
| `all` | Tạo cả hai (chế độ `fixed`: chỉ token) | Tắt cả hai |

Khác biệt: `regenerate` thay bằng thông tin mới còn dùng được; `revoke` chỉ tắt, không tạo mới. Sau `revoke`, `/umcp test` báo `credentials: FAIL` và mọi request bị từ chối cho đến khi bạn chạy `/umcp regenerate`. Thu hồi được ghi xuống đĩa nên **vẫn có hiệu lực sau khi khởi động lại server**.

## 2. Plugin thực sự làm gì

| Yêu cầu | Cách thực hiện trong mã | Kiểm thử |
|---|---|---|
| Token mới từ bộ sinh số an toàn | `SecureRandom`: 32 byte, tiền tố `umcp_` | Test độ dài/độ ngẫu nhiên (`tokensAndEndpointIdsAreRandomAndLong`) |
| Endpoint thật sự đổi (chế độ `dynamic`) | Mã endpoint mới 18 byte ngẫu nhiên; đường dẫn cũ không còn tồn tại trên server | Test đo bằng HTTP: URL cũ trả 404 sau khi đổi |
| Thông tin cũ vô hiệu **ngay** | Một "thế hệ" (`generation`) tăng lên mỗi lần đổi; bản mới thay bản cũ trong bộ nhớ trước khi lệnh trả về | Test: token cũ trên endpoint cũ 404, trên endpoint mới 401; token mới trên endpoint cũ 404 |
| Cắt phiên đã xác thực trước đó | Mọi phiên gắn với thế hệ lúc tạo; đổi thế hệ thì phiên bị xóa, luồng SSE bị đóng; phiên cũ dù dùng thông tin mới vẫn bị từ chối (JSON-RPC `-32001`, HTTP 404) | Test: phiên mở trước khi đổi không dùng lại được; luồng SSE đang mở bị cắt; SDK Python/TS báo mất kết nối và phải kết nối lại |
| Request đang chạy dở khi đổi | Kết quả tính cho thông tin cũ không được gửi đi (401) | Test: công cụ chậm đang chạy, đổi token, kết quả không bị trả về |
| Lưu cấu hình an toàn | `credentials.json` ghi qua file tạm + đổi tên nguyên tử, quyền `rw-------`; chỉ lưu bản băm token | Test: file không chứa token cũ, token mới, hay mã endpoint cũ |
| Ghi đĩa lỗi thì không đổi gì | Lưu trước, đổi trong bộ nhớ sau; lỗi ghi thì thông tin cũ **vẫn còn hiệu lực** và lệnh báo "Không lưu được thông tin mới nên thông tin cũ vẫn còn hiệu lực" | Test mô phỏng đĩa đầy (`aFailedWriteLeavesTheOldCredentialsActive`) |
| Hiển thị cho admin | Người chơi chạy lệnh thấy ngay token và URL mới (bấm để sao chép); console không bao giờ in bí mật: giữ trong bộ nhớ `reveal-window-seconds` để lấy bằng `/umcp credentials` (trong game) hoặc `/umcp export` | Test lõi; phần hiển thị trong game chưa chạy trên Paper |
| AI phải kết nối lại | Thông tin cũ bị từ chối nên client phải dùng thông tin mới. Plugin không đẩy thông tin mới tới AI: bạn phải nhập lại vào nền tảng AI | Test SDK: "the AI reconnects with the NEW credentials" |
| Không chỉ đổi chuỗi hiển thị | Thông tin xác thực phía server (bản băm, mã endpoint, thế hệ) đổi và bị kiểm tra ở mọi request | Các test trên đo bằng request HTTP thật |
| Dọn dẹp | Xóa `connection-info.txt` (nếu có), hủy các yêu cầu phê duyệt đang chờ của client MCP bên ngoài, ghi `audit.log` (`credentials.changed`, không chứa token) | Test lõi |

Đổi `auth.endpoint-mode` trong `config.yml` rồi `/umcp restart` cũng tạo endpoint mới (bản cũ bị bỏ).

## 3. Quy trình khuyến nghị khi nghi lộ token

1. Trong game, bằng tài khoản OP: `/umcp regenerate all confirm`.
2. Sao chép Endpoint URL và token mới từ kết quả (chỉ hiện một lần).
3. Cập nhật vào từng nền tảng AI đang dùng ([Claude](ket-noi-claude.md), [ChatGPT](ket-noi-chatgpt.md), [Gemini](ket-noi-gemini.md)).
4. Xem `/umcp sessions` để chắc chắn không còn client lạ, và `audit.log` để xem các lần kết nối.
5. Nếu bạn dùng reverse proxy và URL cũ có thể đã nằm trong log của proxy: đổi endpoint (không chỉ token) và xóa log cũ.

Nếu cần cắt mọi thứ ngay mà chưa có thông tin mới để thay: `/umcp revoke all confirm`.

## 4. Không bị ảnh hưởng bởi regenerate

- **AI Chat trong game** (`@ai ...`) chạy ngay trong plugin, không đi qua endpoint/token, nên không bị ngắt. Khóa API của nhà cung cấp AI là thứ khác hoàn toàn; `regenerate` không đổi nó. Nếu khóa API bị lộ, hãy thu hồi và đổi khóa ở phía nhà cung cấp.
- Cấu hình `config.yml` và nội dung thế giới.

## 5. Những điều chưa kiểm chứng

- Chạy `/umcp regenerate` / `revoke` trên server Paper thật bằng một người chơi OP (hiển thị, nút sao chép, phân quyền).
- Hành vi của từng nền tảng AI khi bị ngắt kết nối giữa chừng (Claude, ChatGPT, Gemini): tùy phía họ. Mỗi nền tảng có thể cần bạn mở lại kết nối bằng thông tin mới; chưa có nền tảng nào được thử thật.
