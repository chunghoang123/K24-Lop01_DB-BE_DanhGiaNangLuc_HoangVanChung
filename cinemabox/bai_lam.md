# Bài làm CinemaBox – Database + Backend

Họ tên:
Mã sinh viên:
Lớp:

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/bookings/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Em chọn khoá bi quan cấp dòng trong cơ sở dữ liệu (**Pessimistic Write Lock** – `SELECT ... FOR UPDATE` qua `@Lock(LockModeType.PESSIMISTIC_WRITE)` trong `ShowtimeRepository.findByIdForUpdate`) kết hợp ràng buộc `CHECK (available_seats >= 0)` ngay trong `schema.sql` làm lớp bảo vệ thứ hai. Cách này phù hợp hơn khoá lạc quan (`@Version`) hay trừ ghế trước ngoài transaction vì: (1) mọi request vào cùng một suất chiếu được tuần tự hoá ngay trên dòng suất chiếu, không bao giờ xảy ra đọc trùng `available_seats` hay bán vượt ghế; (2) khi một request bị từ chối thanh toán (`402`), transaction rollback và nhả khoá trước khi request kế tiếp đọc số ghế nên request hợp lệ không bị từ chối oan `409 NOT_ENOUGH_SEATS`; (3) cấu hình sẵn `LOCK_TIMEOUT=10000` của H2 cùng pool kết nối HikariCP giúp hàng chục request đồng thời (80 ms/lượt) chạy tuần tự ổn định không bị timeout. Với API huỷ vé `POST /api/bookings/{id}/cancel`, em khoá dòng `booking` trước rồi mới khoá dòng `showtime` (`findByIdForUpdate`) nên tránh được hoàn ghế hai lần và không gây deadlock. Em đã kiểm chứng bằng các test đa luồng thực tế (`TestRestTemplate` + `ExecutorService` + `CountDownLatch`) trong `BookingConcurrencyAndPaymentTest` và toàn bộ đều chạy xanh.

### Cách bạn hoàn tác khi thanh toán lỗi

Toàn bộ luồng đặt vé trong `BookingService.create(...)` chạy trong một `@Transactional` duy nhất: sau khi khoá dòng `showtimes`, kiểm tra đủ ghế và trừ `available_seats` (`saveAndFlush`), hệ thống mới gọi `PaymentGateway.charge(customerId, totalAmount)`. Khi cổng thanh toán từ chối, `FakePaymentGateway` ném `PaymentFailedException` (là `RuntimeException`), Spring Transaction tự động rollback toàn bộ transaction ở mức CSDL: lệnh trừ `available_seats` bị huỷ bỏ hoàn toàn về đúng số ghế ban đầu, không có bản ghi `bookings` trạng thái `CONFIRMED` nào được ghi nhận, và `GlobalExceptionHandler` chuyển ngoại lệ này thành mã HTTP `402` với `error: "PAYMENT_FAILED"`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

1. **`vn.rikkei.cinemabox.BookingConcurrencyAndPaymentTest`** (10 test – dùng `RANDOM_PORT` + `TestRestTemplate`):
   - `createBookingStandardCustomerSuccess`: đặt vé cho khách `STANDARD`, kiểm tra `201`, đủ 8 trường JSON, `totalAmount`, `paymentRef`, `createdAt` và `available_seats` giảm đúng.
   - `createBookingGoldCustomerGets15PercentDiscountFlooredToDong`: đặt vé cho khách `GOLD` với giá lẻ `75.001`, kiểm tra giảm 15% làm tròn xuống tới đồng (`63.750`).
   - `createBookingValidationAndNotFoundErrors`: kiểm tra `400 VALIDATION_FAILED` khi thiếu trường hoặc `quantity` ngoài `[1..8]`, và `404 NOT_FOUND` khi `customerId`/`showtimeId` không tồn tại.
   - `createBookingNotEnoughSeatsReturns409AndChangesNothing`: đặt quá số ghế trống, kiểm tra `409 NOT_ENOUGH_SEATS`, `available_seats` và bảng `bookings` không đổi.
   - `createBookingPaymentFailedRollsBackSeatsAndLeavesNoConfirmedBooking`: đặt vé có tổng tiền `1.250.000 > 1.000.000`, kiểm tra trả `402 PAYMENT_FAILED`, `available_seats` hoàn tác nguyên vẹn và không có vé `CONFIRMED` nào được lưu.
   - `databaseConstraintRejectsNegativeAvailableSeats`: chạy SQL cập nhật `available_seats = -1` trực tiếp và xác nhận CSDL chặn bằng `CHECK (available_seats >= 0)`.
   - `cancelConfirmedBookingRestoresSeatsAndRejectsSecondCancel`: huỷ vé `CONFIRMED` trả `200 CANCELLED` và hoàn ghế; huỷ lại lần 2 trả `409 INVALID_STATE`; huỷ id không tồn tại trả `404 NOT_FOUND`.
   - `concurrentBookingsNeverOversellAndSatisfySeatInvariant`: bắn đồng thời 12 luồng (mỗi luồng 2 vé) vào suất có 8 ghế, kiểm tra đúng 4 lượt `201`, 8 lượt `409 NOT_ENOUGH_SEATS`, `available_seats == 0`, bất biến `ghế đầu == ghế còn + tổng vé CONFIRMED`, và mọi vé `CONFIRMED` đều có `payment_ref`.
   - `concurrentBookingsMixedWithPaymentFailuresReturnExactStatusesAndPreserveSeats`: bắn đồng thời 4 luồng hợp lệ (2 vé) lẫn 4 luồng vượt hạn mức thanh toán (5 vé) vào suất 14 ghế, kiểm tra đủ 4 lượt `201`, 4 lượt `402 PAYMENT_FAILED`, `available_seats == 6` và thoả bất biến số ghế.
   - `concurrentCancelSameBookingOnlySucceedsOnce`: bắn đồng thời 5 luồng huỷ cùng 1 vé `CONFIRMED`, kiểm tra chỉ đúng 1 luồng `200`, 4 luồng `409 INVALID_STATE` và ghế chỉ hoàn đúng 1 lần.

2. **`vn.rikkei.cinemabox.BookingAndCustomerApiTest`** (15 test): kiểm tra đầy đủ `GET /api/bookings/{id}` (vé `CANCELLED`, `CONFIRMED`, `404`, `400`) và API khách hàng (`POST /api/customers`, `GET /api/customers/{id}`, `GET /api/customers` phân trang, validate từng trường, trùng email `409`, JSON sai định dạng `400` không trả `500`).

3. **`vn.rikkei.cinemabox.SqlQueriesTest`** (6 test): chạy trực tiếp 6 tệp SQL (`I1`, `I2`, `I3`, `F1`, `F2`, `F3`) trên H2, kiểm tra tên cột, thứ tự sắp xếp, phòng chưa có suất chiếu và đầy đủ case hợp lệ / vi phạm ràng buộc của bảng `promotions`.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | So sánh hai cách chống oversell khi có `FakePaymentGateway` ngủ 80 ms: (A) giữ `SELECT ... FOR UPDATE` trong 1 transaction, hay (B) trừ ghế trước ở transaction ngắn rồi gọi cổng thanh toán bên ngoài và bù ghế nếu lỗi | Phân tích ưu/nhược cả hai cách: cách (B) gọi thanh toán song song nhanh hơn nhưng khi request lỗi thanh toán tạm giữ ghế rồi mới hoàn, request hợp lệ đi vào đúng lúc đó có thể bị từ chối oan `409 NOT_ENOUGH_SEATS`; cách (A) giữ khoá dòng `showtimes` qua bước thanh toán, kết hợp `LOCK_TIMEOUT=10000` đã cấu hình sẵn | **Giữ cách (A), bỏ cách (B)** vì đề yêu cầu rõ chỉ trả `409 NOT_ENOUGH_SEATS` khi thật sự hết ghế kể cả khi lẫn request `402`. Đã kiểm chứng trực tiếp bằng test `concurrentBookingsMixedWithPaymentFailuresReturnExactStatusesAndPreserveSeats` (4 luồng `201` + 4 luồng `402` đồng thời chạy xanh 100%, không luồng hợp lệ nào bị `409` oan). |
| 2 | Cách tính giảm giá 15% cho khách `GOLD` làm tròn xuống tới đồng tránh sai số dấu phẩy động | Không dùng `(long) (rawAmount * 0.85)` vì số thực IEEE 754 có thể lệch 1 đồng; dùng phép chia nguyên `(rawAmount * 85L) / 100L` | **Giữ nguyên** vì chính xác tuyệt đối với kiểu `long` và tự động làm tròn xuống cho số dương. Đã kiểm chứng với giá lẻ `75.001` cho ra đúng `63.750` trong test `createBookingGoldCustomerGets15PercentDiscountFlooredToDong`. |
| 3 | Cách viết API huỷ vé `POST /api/bookings/{id}/cancel` an toàn khi huỷ đồng thời hoặc huỷ song song với đặt vé, và thêm ràng buộc `available_seats >= 0` trong `schema.sql` | Khoá dòng `bookings` (`PESSIMISTIC_WRITE`) trước để chặn huỷ trùng, rồi khoá dòng `showtimes` để cộng trả ghế; thêm `CONSTRAINT chk_showtimes_available_seats CHECK (available_seats >= 0)` trong `schema.sql` | **Giữ và bổ sung thêm test** `concurrentCancelSameBookingOnlySucceedsOnce` (5 luồng huỷ cùng 1 vé chỉ 1 luồng thành công) và `databaseConstraintRejectsNegativeAvailableSeats` (DB chặn `available_seats = -1`) để kiểm chứng thực tế bằng `./gradlew test`. |
