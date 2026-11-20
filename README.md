# payment-service

Nhận thanh toán (**kênh thu**) và chi hộ (**kênh chi**) qua **PayOS**, ghi **nhật ký** cho mọi sự kiện.

- Spring Boot 3.5, Java 21, hexagonal: `core` (domain + use case, không phụ thuộc Spring) · `api` (REST, webhook, security) · `infra` (JPA, PayOS client) · `apps` (wiring).
- Database `payment` (Postgres). Schema do `database-migration/changelog/payment/` tạo, app chạy `ddl-auto=validate`. Bản sao changelog nằm trong `infra/src/main/resources/db/changelog` để chạy local.
- Context path trên cluster: `/payment`, tức `https://api-ko-sync.io.vn/payment/...`.

## Luồng thanh toán

```
Frontend ──POST /api/v1/payments──▶ payment-service ──POST /v2/payment-requests──▶ PayOS
   ◀──────── checkoutUrl, qrCode ────────┘   (payment PENDING + log LINK_CREATED)
Người dùng chuyển khoản trên trang PayOS
PayOS ──POST /api/v1/payments/webhook/payos──▶ payment-service
          verify HMAC → khoá dòng theo orderCode → PAID + log WEBHOOK_PAID
PayOS chuyển trình duyệt về PAYMENT_RETURN_URL → frontend gọi POST /{id}/sync (phòng webhook chậm)
```

## API

| Method | Path | Quyền | Mô tả |
|---|---|---|---|
| POST | `/api/v1/payments` | JWT role `business` / `admin` | Tạo link. Body: `amount` (VND, ≥ 1.000), `description` (≤ 25 ký tự không dấu, tuỳ chọn), `referenceType` + `referenceId` (vd `CAMPAIGN` + campaignId), `returnUrl`, `cancelUrl`, `buyerName` |
| GET | `/api/v1/payments/mine` | JWT | 100 payment mới nhất của tôi |
| GET | `/api/v1/payments/{id}` | Chủ payment / admin | Chi tiết + `checkoutUrl`, `qrCode` |
| GET | `/api/v1/payments/{id}/transactions` | Chủ payment / admin | Nhật ký giao dịch |
| POST | `/api/v1/payments/{id}/cancel?reason=` | Chủ payment / admin | Huỷ link (chỉ khi `PENDING`) |
| POST | `/api/v1/payments/{id}/sync` | Chủ payment / admin | Đọc trạng thái từ PayOS |
| POST | `/api/v1/payments/webhook/payos` | Chữ ký PayOS | Webhook. Sai chữ ký trả 400; đúng chữ ký luôn trả 200 |
| GET | `/api/v1/internal/payments/{id}` | `X-Internal-Secret` | Cho service khác kiểm tra trạng thái |

Trạng thái: `PENDING` → `PAID` | `CANCELLED` | `EXPIRED` | `FAILED` (không tạo được link).
Payment `CANCELLED`/`EXPIRED` mà PayOS vẫn báo nhận đủ tiền (chuyển khoản trễ) thì chuyển `PAID`, nhật ký giữ `status_from`.

## Nhật ký giao dịch (`payment_transactions`)

Bảng append-only, chỉ insert. Mỗi sự kiện ghi 1 dòng:

| event_type | Khi nào |
|---|---|
| `LINK_CREATED` / `LINK_CREATE_FAILED` | Gọi PayOS tạo link |
| `WEBHOOK_PAID` | Webhook hợp lệ, đủ tiền |
| `WEBHOOK_DUPLICATE` | PayOS gửi lại webhook đã xử lý |
| `WEBHOOK_AMOUNT_MISMATCH` | Nhận ít hơn số tiền cần (không chuyển PAID) |
| `WEBHOOK_FAILED` | Webhook có code khác `00` |
| `WEBHOOK_UNKNOWN_ORDER` | orderCode không có trong DB (vd webhook test của PayOS) |
| `WEBHOOK_INVALID_SIGNATURE` | Sai chữ ký (bị từ chối) |
| `CANCELLED`, `STATUS_SYNCED` | Huỷ / đồng bộ |

Mỗi dòng lưu: số tiền, mã tham chiếu ngân hàng (`reference`), thời điểm giao dịch, tài khoản người chuyển (`counter_account_*`), code/desc của PayOS, chữ ký hợp lệ hay không, và JSON gốc (`raw_payload`) để đối soát.
API `/transactions` **không** trả `raw_payload` và số tài khoản người chuyển.

## Chi hộ (kênh chi PayOS)

Chuyển tiền từ tài khoản nguồn chi của nền tảng tới tài khoản ngân hàng (vd trả KOC). Chỉ ADMIN, hoặc service nội bộ có `PAYOUT_INTERNAL_SECRET`.

| Method | Path | Mô tả |
|---|---|---|
| POST | `/api/v1/payouts` | Tạo + gửi lệnh chi. Body: `amount`, `description` (≤ 25 ký tự không dấu), `toBin` (BIN 6 số), `toAccountNumber`, `category[]`, `sourceType` + `sourceId` (vd `CAMPAIGN_TASK` + taskId, chặn chi 2 lần), `recipientKocId` |
| GET | `/api/v1/payouts?status=&limit=` | Danh sách |
| GET | `/api/v1/payouts/{id}` · `/{id}/events` | Chi tiết · nhật ký |
| POST | `/api/v1/payouts/{id}/sync` | Đọc trạng thái từ PayOS |
| GET | `/api/v1/payouts/balance` | Số dư tài khoản nguồn chi (data PayOS) |
| POST / GET | `/api/v1/internal/payouts` · `/{id}` | Service nội bộ, header `X-Payout-Secret`, `X-Caller`; bắt buộc sourceType + sourceId |

**Không chi trùng:** lưu PENDING trước khi gọi PayOS; `x-idempotency-key` = id lệnh chi (cố định).
PayOS từ chối rõ ràng → `FAILED`. Lỗi mạng / timeout / chữ ký phản hồi sai → giữ `PENDING` (không báo thất bại).
Job đối soát (2 phút/lần) tra lệnh chi theo `referenceId`; PayOS chưa có mới gửi lại (cùng key), tối đa 5 lần rồi chờ người kiểm tra.
`PROCESSING` → hỏi `GET /v1/payouts/{id}` đến khi `SUCCEEDED` / `FAILED` / `CANCELLED` / `REVERSED` (PayOS không có webhook cho lệnh chi).

Chữ ký kênh chi khác kênh thu: header `x-signature` = HMAC-SHA256 trên toàn bộ body (key sắp xếp đệ quy, mảng/object → JSON,
`encodeURIComponent` key và value), checksum key của kênh chi; phản hồi ký `data` ở header `x-signature`.
Theo SDK chính thức `payos-lib-node`; test so với vector sinh từ thuật toán SDK. **Chưa thử với PayOS thật.**

Bảng: `payouts`, `payout_events` (append-only, không trả `raw_payload`; API che số tài khoản, chỉ hiện 4 số cuối).

## Cấu hình

Xem `.env.example`. Kênh chi tuỳ chọn (`PAYOS_PAYOUT_*` trống = tắt). Bắt buộc phải có: `PAYOS_CLIENT_ID`, `PAYOS_API_KEY`, `PAYOS_CHECKSUM_KEY` (thiếu thì app dừng ngay lúc khởi động) và `PAYMENT_INTERNAL_SECRET`.

**Đăng ký webhook:** my.payos.vn → Kênh thanh toán → Webhook → điền `https://api-ko-sync.io.vn/payment/api/v1/payments/webhook/payos`. Khi lưu, PayOS gửi 1 webhook test (orderCode lạ); service trả 200 và ghi log `WEBHOOK_UNKNOWN_ORDER`.

## Chạy local

```bash
cp .env.example .env   # điền key PayOS, DB; LIQUIBASE_ENABLED=true
./gradlew :apps:bootRun
./gradlew build        # unit test core + integration test (H2 + PayOS giả)
```
