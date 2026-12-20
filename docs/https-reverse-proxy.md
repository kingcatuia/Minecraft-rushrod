# HTTPS, reverse proxy và tunnel

> **Chưa kiểm chứng trên môi trường thật.** Các ví dụ Caddy, nginx, Cloudflare Tunnel dưới đây là mẫu cấu hình thông dụng viết theo tài liệu của từng phần mềm; mình **chưa chạy** chúng với plugin. Phần của plugin (đọc `X-Forwarded-For` từ proxy tin cậy, từ chối cổng công khai không TLS) có test tự động ở lớp lõi; listener HTTPS tích hợp sẵn (`server.tls`) **chưa được thử** và `trusted-proxies` chưa thử với proxy thật.

## 1. Vì sao cần

Mặc định plugin chỉ nghe HTTP thường trên `127.0.0.1:8765`: an toàn vì không ai ngoài máy chủ truy cập được, nhưng cũng nghĩa là AI trên đám mây (Claude, ChatGPT, Gemini) không tới được. Các nền tảng đó đòi một địa chỉ **HTTPS công khai**; riêng Claude đòi cổng **443** (xem [ket-noi-claude.md](ket-noi-claude.md)). Cách thông thường là để một reverse proxy (hoặc tunnel) nhận HTTPS ở cổng 443 rồi chuyển vào `127.0.0.1:8765`.

```
AI (đám mây) --HTTPS 443--> reverse proxy / tunnel --HTTP--> 127.0.0.1:8765 (plugin)
```

Token đi trong header `Authorization`; nếu không có TLS, bất kỳ ai trên đường truyền đọc được token. Vì vậy plugin **từ chối khởi động** khi `server.host` là địa chỉ ngoài loopback mà không bật TLS (trừ khi bạn tự đặt `server.allow-insecure-public-bind: true`, không khuyến nghị).

## 2. Cấu hình plugin phía sau proxy

```yaml
server:
  host: "127.0.0.1"                       # giữ nguyên: chỉ proxy cùng máy mới vào được
  port: 8765
  base-path: "/mcp"
  public-url: "https://mc.example.com"    # địa chỉ công khai, KHÔNG kèm /mcp: dùng để hiển thị URL cho admin
  trusted-proxies: ["127.0.0.1", "::1"]   # địa chỉ của proxy khi nó kết nối tới plugin
```

Sau đó `/umcp restart` và `/umcp test`. Mục `client-address` của `/umcp test` cảnh báo nếu bạn dùng proxy mà `trusted-proxies` trống.

**`trusted-proxies` rất quan trọng.** Plugin chỉ tin header `X-Forwarded-For` khi kết nối TCP tới từ một địa chỉ trong danh sách này, và khi đó lấy địa chỉ ngoài cùng bên phải **không** thuộc danh sách (nên client không thể giả địa chỉ của mình). Nếu để trống khi dùng proxy, mọi request đều trông như đến từ địa chỉ của proxy: giới hạn tần suất và khóa IP khi sai xác thực sẽ áp dụng chung cho tất cả client, nghĩa là một kẻ thử đoán token có thể làm cả AI hợp lệ bị khóa. Ngược lại, đừng đưa vào danh sách những địa chỉ không phải proxy của bạn.

## 3. Ví dụ Caddy (tự lấy chứng chỉ Let's Encrypt)

```
mc.example.com {
    reverse_proxy 127.0.0.1:8765 {
        flush_interval -1
    }
}
```

`flush_interval -1` tắt bộ đệm để luồng SSE (kênh MCP kiểu cũ) và phản hồi dạng luồng đến nơi ngay. Caddy tự thêm `X-Forwarded-For`. Cần: tên miền trỏ về máy chủ, cổng 80 và 443 mở.

## 4. Ví dụ nginx

```nginx
server {
    listen 443 ssl;
    server_name mc.example.com;
    ssl_certificate     /etc/letsencrypt/live/mc.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/mc.example.com/privkey.pem;

    location /mcp/ {
        proxy_pass http://127.0.0.1:8765;     # không thêm đường dẫn: giữ nguyên /mcp/...
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header Connection "";
        proxy_buffering off;                   # bắt buộc cho SSE
        proxy_read_timeout 1h;                 # luồng SSE sống lâu
    }
}
```

Chỉ chuyển tiếp đường dẫn `/mcp/` (đúng bằng `server.base-path`); đừng chuyển cả `/`.

## 5. Tunnel (khi không cài được proxy hoặc không có IP công khai)

Hosting Minecraft dạng bảng điều khiển thường không cho chạy chương trình khác trên cùng máy; khi đó bạn cần một VPS, hoặc một dịch vụ tunnel chạy được trên máy chứa server. Ví dụ Cloudflare Tunnel (`cloudflared`): tạo tunnel có tên và gán một tên miền công khai trỏ về `http://127.0.0.1:8765`; `cloudflared` chạy cùng máy nên địa chỉ kết nối tới plugin là `127.0.0.1` (đã nằm trong `trusted-proxies`). Cú pháp cụ thể do Cloudflare quy định: xem tài liệu của họ. Với tunnel, bạn đang tin nhà cung cấp tunnel nhìn thấy toàn bộ lưu lượng (kể cả token).

Tunnel "nhanh" cấp địa chỉ ngẫu nhiên đổi mỗi lần chạy không phù hợp làm endpoint cố định cho AI.

## 6. HTTPS tích hợp sẵn (`server.tls`)

Nếu không muốn proxy (ví dụ mạng nội bộ hoặc VPN):

```yaml
server:
  host: "0.0.0.0"
  tls:
    enabled: true
    keystore: "tls/keystore.p12"      # PKCS12, đường dẫn tương đối với thư mục plugin hoặc tuyệt đối
    keystore-password: ""             # mật khẩu kho khóa (được ghi trong file này: giữ quyền đọc hạn chế)
```

Plugin đọc kho khóa PKCS12 (cùng chứng chỉ và khóa riêng); không tự cấp chứng chỉ. `/umcp test` mục `tls` cho biết chủ thể và ngày hết hạn. Cổng 443 trên Linux cần quyền đặc biệt, nên dùng proxy là cách dễ hơn cho Claude. Đường này **chưa được thử**.

## 7. Kiểm tra chuỗi kết nối

Không dán token vào lịch sử lệnh. Từ một máy bên ngoài:

```bash
# 1. Không kèm token phải bị từ chối (chế độ bearer): mong đợi 401
curl -i https://mc.example.com/mcp/<mã>

# 2. Với token (nhập ẩn): mong đợi HTTP 200 và nội dung chứa serverInfo
#    (định dạng JSON thường hoặc một sự kiện SSE `data: {...}`, tùy header Accept)
read -rs UMCP_TOKEN; export UMCP_TOKEN
curl -sS https://mc.example.com/mcp/<mã> \
  -H "Authorization: Bearer $UMCP_TOKEN" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"0"}}}'
unset UMCP_TOKEN
```

Rồi `/umcp sessions` và `audit.log` sẽ thấy phiên/yêu cầu tương ứng. Lưu ý `/umcp test` chỉ thử trên địa chỉ nội bộ của chính server (không đi qua proxy hay tên miền công khai), nên không thay thế được các lệnh `curl` ở trên.

## 8. Củng cố an toàn

- Chỉ mở cổng 443 (và 80 nếu cấp chứng chỉ tự động). **Không mở cổng 8765 ra ngoài**; plugin nghe ở loopback nên mặc định đã vậy.
- Chế độ `endpoint-secret`: mã bí mật nằm trong đường dẫn, nên nó sẽ xuất hiện trong nhật ký truy cập của proxy. Tắt hoặc che đường dẫn trong log truy cập, và giới hạn ai đọc được log.
- Có thể thêm giới hạn tần suất ở proxy, và nếu bạn chỉ dùng một nền tảng, giới hạn theo dải IP do nền tảng đó công bố. Việc này bổ sung chứ không thay thế token.
- Header `Origin`: yêu cầu từ trình duyệt có `Origin` không nằm trong `security.allowed-origins` bị từ chối 403; client không phải trình duyệt không gửi `Origin`, nên không bị ảnh hưởng.
- Sau khi nghi lộ URL/token (log proxy, ảnh chụp màn hình...): `/umcp regenerate all confirm` ([regenerate.md](regenerate.md)).
