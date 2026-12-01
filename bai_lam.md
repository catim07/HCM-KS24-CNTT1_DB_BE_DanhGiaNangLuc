# Bài làm CinemaBox – Database + Backend

Họ tên: Lê Thanh Cường
Mã sinh viên: N24DTCN009
Lớp: HCM-KS24-CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/bookings/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có): Hoàn thành đầy đủ các truy vấn SQL (I1-I3, F1-F3), thiết kế bảng promotions và các API của tầng Intern và Fresher.

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

- Sử dụng khoá bi quan mức dòng (`@Lock(LockModeType.PESSIMISTIC_WRITE)` tương đương `SELECT ... FOR UPDATE`) trên bảng `showtimes` qua phương thức `ShowtimeRepository.findByIdForUpdate(id)` bên trong transaction `@Transactional` của `BookingService.create(...)`.
- Lý do chọn Pessimistic Locking thay vì Optimistic Locking (`@Version`): khi nhiều luồng đặt cùng một suất chiếu hot, Pessimistic Lock tuần tự hoá đúng trên dòng suất chiếu đó (không khoá các suất chiếu khác), đảm bảo không bán vượt số ghế và không gây từ chối nhầm do xung đột version khi vẫn còn ghế trống.
- Bổ sung thêm ràng buộc tầng cơ sở dữ liệu `CHECK (available_seats >= 0)` trong `schema.sql` làm lớp bảo vệ cuối cùng.
- Đã kiểm chứng bằng hai test đồng thời đa luồng trong `BookingConcurrencyAndPaymentTest`: `datVeDongThoiNhieuLuong_khongBanVuotSoGhe` (15 luồng tranh 5 ghế) và `datVeDongThoiLanThanhToanLoi_duLieuVaMaTraVeChinhXac` (12 luồng lẫn request thanh toán lỗi).

### Cách bạn hoàn tác khi thanh toán lỗi

- Toàn bộ luồng đặt vé (khoá suất chiếu, kiểm tra ghế, trừ `available_seats`, gọi `PaymentGateway.charge(...)`, lưu `Booking`) nằm trong một phương thức `@Transactional`.
- Khi `FakePaymentGateway` từ chối giao dịch (số tiền > 1.000.000 đồng), nó ném `PaymentFailedException` (kế thừa `RuntimeException`). Spring tự động đánh dấu transaction rollback, hoàn tác việc trừ `available_seats`, không ghi bản ghi `Booking` nào và giải phóng khoá dòng để luồng khác tiếp tục.
- `GlobalExceptionHandler` bắt `PaymentFailedException` và trả về HTTP `402` với mã lỗi `PAYMENT_FAILED` đúng định dạng `ApiError`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `vn.rikkei.cinemabox.BookingConcurrencyAndPaymentTest`:
1. `datVeThanhCong_giamGiaGoldVaTruGhe`: Kiểm tra đặt vé hợp lệ cho khách hạng `GOLD`, xác nhận giảm 15% làm tròn xuống tới đồng (`100.001đ -> 85.000đ`), trả `201`, có `paymentRef` và trừ đúng `available_seats`.
2. `datVeThanhToanThatBai_hoanTacDuLieuVaTra402`: Kiểm tra đặt vé vượt hạn mức 1.000.000đ trả về `402 PAYMENT_FAILED`, đồng thời số ghế trống giữ nguyên và không có vé nào được lưu.
3. `datVeLoiValidationVaKhongDuGheVaKhongTonTai`: Kiểm tra `quantity` ngoài `[1..8]` trả `400 VALIDATION_FAILED`, không đủ ghế trả `409 NOT_ENOUGH_SEATS`, khách hàng không tồn tại trả `404 NOT_FOUND` và không làm đổi dữ liệu.
4. `huyVeConfirmed_traLaiGheVaChanHuyLanHai`: Kiểm tra `POST /api/bookings/{id}/cancel` chuyển trạng thái sang `CANCELLED`, hoàn lại số ghế, huỷ lần hai trả `409 INVALID_STATE`, id không tồn tại trả `404 NOT_FOUND`.
5. `rangBuocDb_chanAvailableSeatsAm`: Kiểm tra trực tiếp ràng buộc `CHECK (available_seats >= 0)` trong H2 chặn cập nhật số ghế âm.
6. `datVeDongThoiNhieuLuong_khongBanVuotSoGhe`: Chạy 15 luồng đồng thời đặt vào suất chiếu có 5 ghế, xác nhận đúng 5 request `201`, 10 request `409`, `available_seats = 0`, mọi vé `CONFIRMED` đều có `paymentRef`.
7. `datVeDongThoiLanThanhToanLoi_duLieuVaMaTraVeChinhXac`: Chạy 12 luồng đồng thời (6 request hợp lệ 1 vé + 6 request lỗi thanh toán 5 vé trên suất 6 ghế), xác nhận cả 6 request hợp lệ đều đặt được `201`, các request lỗi trả `402`/`409`, tổng ghế ban đầu luôn bằng ghế còn lại cộng tổng vé `CONFIRMED`.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Nhiều người đặt vé cùng lúc một suất chiếu thì nên khoá bằng @Version hay SELECT FOR UPDATE trên H2? | AI gợi ý 2 cách: thêm cột version để dùng Optimistic Lock kèm retry, hoặc dùng @Lock(LockModeType.PESSIMISTIC_WRITE) khi lấy Showtime. | Mình giữ cách PESSIMISTIC_WRITE và bỏ @Version vì bảng showtimes không cần thêm cột version, lại không sợ bị từ chối nhầm khi nhiều luồng vào cùng lúc. Đã chạy thử test datVeDongThoiNhieuLuong_khongBanVuotSoGhe với 15 luồng tranh 5 ghế thấy đúng 5 vé thành công, không bị âm ghế. |
| 2 | Cách tính giảm 15% cho khách GOLD làm tròn xuống tới đồng bằng kiểu long trong Java. | AI đưa công thức Math.floor(baseAmount * 0.85) ép về long, hoặc tính trực tiếp bằng số nguyên (baseAmount * 85L) / 100L. | Mình sửa sang dùng (baseAmount * 85L) / 100L và bỏ cách dùng double để tránh lệch số lẻ khi nhân số thực. Đã kiểm tra bằng test với giá 100.001đ ra đúng 85.000đ. |
| 3 | Làm API huỷ vé POST /api/bookings/{id}/cancel sao cho không bị cộng lại ghế 2 lần nếu bấm huỷ cùng lúc. | AI gợi ý khoá dòng booking trước bằng findByIdForUpdate, kiểm tra trạng thái CONFIRMED rồi mới khoá showtime để cộng lại ghế. | Mình giữ cách này vì tránh được huỷ trùng và cũng không bị deadlock với lúc đặt vé (lúc đặt chỉ khoá showtime). Đã test lại bằng huyVeConfirmed_traLaiGheVaChanHuyLanHai thấy huỷ lần 2 trả đúng 409 INVALID_STATE. |
