package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.movie.Movie;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.Room;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingConcurrencyAndPaymentTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Customer createCustomer(String memberLevel) {
        Customer c = new Customer();
        c.setFullName("Khách Test " + UUID.randomUUID().toString().substring(0, 6));
        c.setEmail("test." + UUID.randomUUID() + "@example.com");
        c.setPhone("0912345678");
        c.setMemberLevel(memberLevel);
        return customerRepository.save(c);
    }

    private Showtime createShowtime(long price, int availableSeats) {
        Movie m = new Movie();
        m.setTitle("Phim Test " + UUID.randomUUID().toString().substring(0, 6));
        m.setGenre("ACTION");
        m.setDurationMin(120);
        m.setAgeRating("T13");
        m.setReleaseDate(LocalDate.of(2026, 12, 1));
        m = movieRepository.save(m);

        Room r = new Room();
        r.setName("Phòng Test " + UUID.randomUUID().toString().substring(0, 8));
        r.setTotalSeats(Math.max(availableSeats, 50));
        r = roomRepository.save(r);

        Showtime s = new Showtime();
        s.setMovie(m);
        s.setRoom(r);
        s.setStartTime(LocalDateTime.of(2026, 12, 20, 19, 0));
        s.setPrice(price);
        s.setAvailableSeats(availableSeats);
        return showtimeRepository.save(s);
    }

    @Test
    void datVeThanhCong_giamGiaGoldVaTruGhe() throws Exception {
        Customer gold = createCustomer("GOLD");
        // Giá 100.001đ x 1 vé, giảm 15% = 85.000,85đ -> làm tròn xuống 85.000đ
        Showtime showtime = createShowtime(100_001L, 10);

        String body = objectMapper.writeValueAsString(Map.of(
                "customerId", gold.getId(),
                "showtimeId", showtime.getId(),
                "quantity", 1));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(gold.getId()))
                .andExpect(jsonPath("$.showtimeId").value(showtime.getId()))
                .andExpect(jsonPath("$.quantity").value(1))
                .andExpect(jsonPath("$.totalAmount").value(85_000L))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").isNotEmpty());

        Showtime updated = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(9, updated.getAvailableSeats());
    }

    @Test
    void datVeThanhToanThatBai_hoanTacDuLieuVaTra402() throws Exception {
        Customer standard = createCustomer("STANDARD");
        // 300.000 x 4 = 1.200.000 > 1.000.000 -> FakePaymentGateway từ chối
        Showtime showtime = createShowtime(300_000L, 10);
        long bookingsBefore = bookingRepository.count();

        String body = objectMapper.writeValueAsString(Map.of(
                "customerId", standard.getId(),
                "showtimeId", showtime.getId(),
                "quantity", 4));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        // Kiểm tra hoàn tác: số ghế giữ nguyên 10, không có vé CONFIRMED nào được lưu
        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertEquals(10, after.getAvailableSeats());
        assertEquals(bookingsBefore, bookingRepository.count());
    }

    @Test
    void datVeLoiValidationVaKhongDuGheVaKhongTonTai() throws Exception {
        Customer c = createCustomer("STANDARD");
        Showtime s = createShowtime(100_000L, 2);

        // quantity = 9 (ngoài 1..8) -> 400 VALIDATION_FAILED
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", c.getId(),
                                "showtimeId", s.getId(),
                                "quantity", 9))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        // Không đủ ghế (yêu cầu 3 > 2) -> 409 NOT_ENOUGH_SEATS
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", c.getId(),
                                "showtimeId", s.getId(),
                                "quantity", 3))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));

        // Khách không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", 999999L,
                                "showtimeId", s.getId(),
                                "quantity", 1))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        assertEquals(2, showtimeRepository.findById(s.getId()).orElseThrow().getAvailableSeats());
    }

    @Test
    void huyVeConfirmed_traLaiGheVaChanHuyLanHai() throws Exception {
        Customer c = createCustomer("STANDARD");
        Showtime s = createShowtime(100_000L, 5);

        MvcResult createdResult = mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", c.getId(),
                                "showtimeId", s.getId(),
                                "quantity", 3))))
                .andExpect(status().isCreated())
                .andReturn();

        Long bookingId = objectMapper.readTree(createdResult.getResponse().getContentAsString()).get("id").asLong();
        assertEquals(2, showtimeRepository.findById(s.getId()).orElseThrow().getAvailableSeats());

        // Huỷ vé lần 1 -> 200 OK, status = CANCELLED, trả lại 3 ghế
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertEquals(5, showtimeRepository.findById(s.getId()).orElseThrow().getAvailableSeats());

        // Huỷ vé lần 2 -> 409 INVALID_STATE
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/bookings/999999/cancel"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void rangBuocDb_chanAvailableSeatsAm() {
        Showtime s = createShowtime(100_000L, 5);
        assertThrows(DataAccessException.class, () ->
                jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = ?", s.getId()));
    }

    @Test
    void datVeDongThoiNhieuLuong_khongBanVuotSoGhe() throws Exception {
        Customer c = createCustomer("STANDARD");
        int initialSeats = 5;
        int totalRequests = 15;
        Showtime s = createShowtime(100_000L, initialSeats);

        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        String payload = objectMapper.writeValueAsString(Map.of(
                "customerId", c.getId(),
                "showtimeId", s.getId(),
                "quantity", 1));

        for (int i = 0; i < totalRequests; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return mvc.perform(post("/api/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            }));
        }

        ready.await();
        start.countDown();

        int okCount = 0;
        int conflictCount = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 201) {
                okCount++;
            } else if (code == 409) {
                conflictCount++;
            } else {
                fail("Mã trạng thái không mong đợi: " + code);
            }
        }
        pool.shutdown();

        assertEquals(initialSeats, okCount);
        assertEquals(totalRequests - initialSeats, conflictCount);

        Showtime after = showtimeRepository.findById(s.getId()).orElseThrow();
        assertEquals(0, after.getAvailableSeats());

        List<Booking> confirmed = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(s.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        assertEquals(initialSeats, confirmed.size());
        assertTrue(confirmed.stream().allMatch(b -> b.getPaymentRef() != null && !b.getPaymentRef().isBlank()));
    }

    @Test
    void datVeDongThoiLanThanhToanLoi_duLieuVaMaTraVeChinhXac() throws Exception {
        Customer c = createCustomer("STANDARD");
        int initialSeats = 6;
        // Giá 250.000đ: đặt 1 vé = 250.000 (thành công), đặt 5 vé = 1.250.000 (thanh toán lỗi 402)
        Showtime s = createShowtime(250_000L, initialSeats);

        int validRequests = 6;
        int failingPaymentRequests = 6;
        int totalRequests = validRequests + failingPaymentRequests;

        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        String validPayload = objectMapper.writeValueAsString(Map.of(
                "customerId", c.getId(),
                "showtimeId", s.getId(),
                "quantity", 1));
        String failPayload = objectMapper.writeValueAsString(Map.of(
                "customerId", c.getId(),
                "showtimeId", s.getId(),
                "quantity", 5));

        for (int i = 0; i < totalRequests; i++) {
            String body = (i % 2 == 0) ? validPayload : failPayload;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return mvc.perform(post("/api/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            }));
        }

        ready.await();
        start.countDown();

        int count201 = 0;
        int count402 = 0;
        int count409 = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 201) {
                count201++;
            } else if (code == 402) {
                count402++;
            } else if (code == 409) {
                count409++;
            } else {
                fail("Mã trạng thái không mong đợi: " + code);
            }
        }
        pool.shutdown();

        // Tất cả 6 request hợp lệ đều phải mua được vì request lỗi thanh toán đã hoàn tác ghế
        assertEquals(validRequests, count201);
        assertEquals(failingPaymentRequests, count402 + count409);

        Showtime after = showtimeRepository.findById(s.getId()).orElseThrow();
        assertEquals(0, after.getAvailableSeats());

        List<Booking> confirmed = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(s.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        int totalTicketsSold = confirmed.stream().mapToInt(Booking::getQuantity).sum();
        assertEquals(initialSeats, after.getAvailableSeats() + totalTicketsSold);
        assertTrue(confirmed.stream().allMatch(b -> b.getPaymentRef() != null && !b.getPaymentRef().isBlank()));
    }
}
