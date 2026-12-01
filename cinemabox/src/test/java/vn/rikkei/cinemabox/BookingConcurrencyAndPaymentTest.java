package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingConcurrencyAndPaymentTest {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Showtime createTestShowtime(long price, int availableSeats) {
        Showtime s = new Showtime();
        s.setMovie(movieRepository.findById(1L).orElseThrow());
        s.setRoom(roomRepository.findById(1L).orElseThrow());
        s.setStartTime(LocalDateTime.of(2026, 12, 20, 19, 0));
        s.setPrice(price);
        s.setAvailableSeats(availableSeats);
        return showtimeRepository.saveAndFlush(s);
    }

    private void cleanupShowtime(Long showtimeId) {
        jdbcTemplate.update("DELETE FROM bookings WHERE showtime_id = ?", showtimeId);
        jdbcTemplate.update("DELETE FROM showtimes WHERE id = ?", showtimeId);
    }

    private HttpEntity<Map<String, Object>> jsonEntity(Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    @Test
    void createBookingStandardCustomerSuccess() {
        Showtime showtime = createTestShowtime(80_000L, 10);
        try {
            // customerId=2 là Trần Thị Bình (STANDARD)
            ResponseEntity<Map> res = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 2)),
                    Map.class);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            Map<?, ?> body = res.getBody();
            assertThat(body).isNotNull();
            assertThat(body).hasSize(8);
            assertThat(((Number) body.get("customerId")).longValue()).isEqualTo(2L);
            assertThat(((Number) body.get("showtimeId")).longValue()).isEqualTo(showtime.getId());
            assertThat(((Number) body.get("quantity")).intValue()).isEqualTo(2);
            assertThat(((Number) body.get("totalAmount")).longValue()).isEqualTo(160_000L);
            assertThat(body.get("status")).isEqualTo("CONFIRMED");
            assertThat((String) body.get("paymentRef")).matches("PAY-[A-F0-9]{8}");
            assertThat((String) body.get("createdAt")).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}");

            Showtime updated = showtimeRepository.findById(showtime.getId()).orElseThrow();
            assertThat(updated.getAvailableSeats()).isEqualTo(8);
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void createBookingGoldCustomerGets15PercentDiscountFlooredToDong() {
        // 75001 * 1 * 85 / 100 = 63750.85 -> làm tròn xuống = 63750
        Showtime showtime = createTestShowtime(75_001L, 10);
        try {
            // customerId=1 là Nguyễn Văn An (GOLD)
            ResponseEntity<Map> res = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 1, "showtimeId", showtime.getId(), "quantity", 1)),
                    Map.class);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(((Number) res.getBody().get("totalAmount")).longValue()).isEqualTo(63_750L);
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(9);
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void createBookingValidationAndNotFoundErrors() {
        ResponseEntity<Map> invalidQty = rest.postForEntity(
                "/api/bookings",
                jsonEntity(Map.of("customerId", 1, "showtimeId", 1, "quantity", 9)),
                Map.class);
        assertThat(invalidQty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalidQty.getBody().get("error")).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<Map> missingFields = rest.postForEntity(
                "/api/bookings",
                jsonEntity(Map.of()),
                Map.class);
        assertThat(missingFields.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingFields.getBody().get("error")).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<Map> missingCustomer = rest.postForEntity(
                "/api/bookings",
                jsonEntity(Map.of("customerId", 9999, "showtimeId", 1, "quantity", 1)),
                Map.class);
        assertThat(missingCustomer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingCustomer.getBody().get("error")).isEqualTo("NOT_FOUND");

        ResponseEntity<Map> missingShowtime = rest.postForEntity(
                "/api/bookings",
                jsonEntity(Map.of("customerId", 1, "showtimeId", 9999, "quantity", 1)),
                Map.class);
        assertThat(missingShowtime.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingShowtime.getBody().get("error")).isEqualTo("NOT_FOUND");
    }

    @Test
    void createBookingNotEnoughSeatsReturns409AndChangesNothing() {
        Showtime showtime = createTestShowtime(90_000L, 3);
        try {
            ResponseEntity<Map> res = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 4)),
                    Map.class);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(res.getBody().get("error")).isEqualTo("NOT_ENOUGH_SEATS");
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(3);
            Integer bookingCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM bookings WHERE showtime_id = ?", Integer.class, showtime.getId());
            assertThat(bookingCount).isZero();
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void createBookingPaymentFailedRollsBackSeatsAndLeavesNoConfirmedBooking() {
        // 250.000 * 5 = 1.250.000 > hạn mức 1.000.000 -> FakePaymentGateway ném PaymentFailedException
        Showtime showtime = createTestShowtime(250_000L, 10);
        try {
            ResponseEntity<Map> res = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 5)),
                    Map.class);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
            assertThat(res.getBody().get("status")).isEqualTo(402);
            assertThat(res.getBody().get("error")).isEqualTo("PAYMENT_FAILED");

            // Số ghế phải hoàn tác nguyên vẹn = 10 và không còn vé CONFIRMED nào
            Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
            assertThat(after.getAvailableSeats()).isEqualTo(10);

            Integer confirmedCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                    Integer.class, showtime.getId());
            assertThat(confirmedCount).isZero();
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void databaseConstraintRejectsNegativeAvailableSeats() {
        Showtime showtime = createTestShowtime(90_000L, 5);
        try {
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "UPDATE showtimes SET available_seats = -1 WHERE id = ?", showtime.getId()))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void cancelConfirmedBookingRestoresSeatsAndRejectsSecondCancel() {
        Showtime showtime = createTestShowtime(100_000L, 10);
        try {
            ResponseEntity<Map> created = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 3)),
                    Map.class);
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            Long bookingId = ((Number) created.getBody().get("id")).longValue();
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(7);

            // Huỷ vé lần 1 -> 200 CANCELLED, ghế về lại 10
            ResponseEntity<Map> cancelled = rest.postForEntity(
                    "/api/bookings/" + bookingId + "/cancel", null, Map.class);
            assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(cancelled.getBody()).hasSize(8);
            assertThat(((Number) cancelled.getBody().get("id")).longValue()).isEqualTo(bookingId);
            assertThat(cancelled.getBody().get("status")).isEqualTo("CANCELLED");
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(10);

            // Huỷ vé lần 2 -> 409 INVALID_STATE, ghế vẫn 10
            ResponseEntity<Map> secondCancel = rest.postForEntity(
                    "/api/bookings/" + bookingId + "/cancel", null, Map.class);
            assertThat(secondCancel.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(secondCancel.getBody().get("error")).isEqualTo("INVALID_STATE");
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(10);

            // Vé không tồn tại -> 404 NOT_FOUND
            ResponseEntity<Map> notFound = rest.postForEntity(
                    "/api/bookings/99999/cancel", null, Map.class);
            assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(notFound.getBody().get("error")).isEqualTo("NOT_FOUND");
        } finally {
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void concurrentBookingsNeverOversellAndSatisfySeatInvariant() throws Exception {
        int initialSeats = 8;
        int totalRequests = 12;
        int quantityPerRequest = 2;
        Showtime showtime = createTestShowtime(100_000L, initialSeats);

        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        try {
            CountDownLatch ready = new CountDownLatch(totalRequests);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<Map>>> futures = new ArrayList<>();

            for (int i = 0; i < totalRequests; i++) {
                long customerId = (i % 2 == 0) ? 2L : 5L; // STANDARD customers
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return rest.postForEntity(
                            "/api/bookings",
                            jsonEntity(Map.of(
                                    "customerId", customerId,
                                    "showtimeId", showtime.getId(),
                                    "quantity", quantityPerRequest)),
                            Map.class);
                }));
            }

            ready.await();
            start.countDown();

            int createdCount = 0;
            int notEnoughSeatsCount = 0;
            for (Future<ResponseEntity<Map>> f : futures) {
                ResponseEntity<Map> res = f.get();
                if (res.getStatusCode() == HttpStatus.CREATED) {
                    createdCount++;
                    assertThat((String) res.getBody().get("paymentRef")).isNotBlank();
                } else {
                    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(res.getBody().get("error")).isEqualTo("NOT_ENOUGH_SEATS");
                    notEnoughSeatsCount++;
                }
            }

            // 8 ghế, mỗi lượt 2 vé -> đúng 4 lượt thành công, 8 lượt bị 409 NOT_ENOUGH_SEATS
            assertThat(createdCount).isEqualTo(4);
            assertThat(notEnoughSeatsCount).isEqualTo(8);

            assertSeatInvariant(showtime.getId(), initialSeats);
        } finally {
            pool.shutdownNow();
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void concurrentBookingsMixedWithPaymentFailuresReturnExactStatusesAndPreserveSeats() throws Exception {
        // 14 ghế, giá 250.000:
        // - 4 request hợp lệ (qty=2, total=500.000 <= 1.000.000) -> tiêu 8 ghế, còn dư 6 ghế
        // - 4 request lỗi thanh toán (qty=5, total=1.250.000 > 1.000.000) -> luôn đủ ghế (6 >= 5) nên PHẢI trả 402
        int initialSeats = 14;
        Showtime showtime = createTestShowtime(250_000L, initialSeats);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch ready = new CountDownLatch(8);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<Map>>> validFutures = new ArrayList<>();
            List<Future<ResponseEntity<Map>>> failFutures = new ArrayList<>();

            for (int i = 0; i < 4; i++) {
                validFutures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return rest.postForEntity(
                            "/api/bookings",
                            jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 2)),
                            Map.class);
                }));
                failFutures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return rest.postForEntity(
                            "/api/bookings",
                            jsonEntity(Map.of("customerId", 5, "showtimeId", showtime.getId(), "quantity", 5)),
                            Map.class);
                }));
            }

            ready.await();
            start.countDown();

            for (Future<ResponseEntity<Map>> f : validFutures) {
                ResponseEntity<Map> res = f.get();
                assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                assertThat(res.getBody().get("status")).isEqualTo("CONFIRMED");
                assertThat((String) res.getBody().get("paymentRef")).isNotBlank();
            }
            for (Future<ResponseEntity<Map>> f : failFutures) {
                ResponseEntity<Map> res = f.get();
                assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
                assertThat(res.getBody().get("error")).isEqualTo("PAYMENT_FAILED");
            }

            Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
            assertThat(after.getAvailableSeats()).isEqualTo(6);
            assertSeatInvariant(showtime.getId(), initialSeats);
        } finally {
            pool.shutdownNow();
            cleanupShowtime(showtime.getId());
        }
    }

    @Test
    void concurrentCancelSameBookingOnlySucceedsOnce() throws Exception {
        Showtime showtime = createTestShowtime(100_000L, 10);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            ResponseEntity<Map> created = rest.postForEntity(
                    "/api/bookings",
                    jsonEntity(Map.of("customerId", 2, "showtimeId", showtime.getId(), "quantity", 3)),
                    Map.class);
            Long bookingId = ((Number) created.getBody().get("id")).longValue();

            CountDownLatch ready = new CountDownLatch(5);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<Map>>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return rest.postForEntity("/api/bookings/" + bookingId + "/cancel", null, Map.class);
                }));
            }

            ready.await();
            start.countDown();

            int okCount = 0;
            int invalidStateCount = 0;
            for (Future<ResponseEntity<Map>> f : futures) {
                ResponseEntity<Map> res = f.get();
                if (res.getStatusCode() == HttpStatus.OK) {
                    okCount++;
                } else {
                    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(res.getBody().get("error")).isEqualTo("INVALID_STATE");
                    invalidStateCount++;
                }
            }

            assertThat(okCount).isEqualTo(1);
            assertThat(invalidStateCount).isEqualTo(4);
            assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats())
                    .isEqualTo(10);
        } finally {
            pool.shutdownNow();
            cleanupShowtime(showtime.getId());
        }
    }

    private void assertSeatInvariant(Long showtimeId, int initialSeats) {
        int remainingSeats = showtimeRepository.findById(showtimeId).orElseThrow().getAvailableSeats();
        assertThat(remainingSeats).isGreaterThanOrEqualTo(0);

        Integer confirmedSold = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtimeId);
        assertThat(remainingSeats + confirmedSold).isEqualTo(initialSeats);

        Integer missingRefCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED' "
                        + "AND (payment_ref IS NULL OR TRIM(payment_ref) = '')",
                Integer.class, showtimeId);
        assertThat(missingRefCount).isZero();
    }
}
