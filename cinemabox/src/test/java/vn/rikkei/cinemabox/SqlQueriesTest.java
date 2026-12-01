package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class SqlQueriesTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String readSql(String relativePath) throws Exception {
        return Files.readString(Path.of(relativePath), StandardCharsets.UTF_8);
    }

    @Test
    void i1PhimDai() throws Exception {
        String sql = readSql("sql/intern/i1_phim_dai.sql");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).keySet())
                .map(String::toLowerCase)
                .containsExactly("title", "genre", "duration_min");

        assertThat(rows).extracting(r -> r.get("title") != null ? r.get("title") : r.get("TITLE"))
                .containsExactly("Lời Hứa Năm Ấy", "Ba Chàng Ngốc Ở Đà Lạt", "Nụ Cười Mùa Thu");
    }

    @Test
    void i2SuatTheoGia() throws Exception {
        String sql = readSql("sql/intern/i2_suat_theo_gia.sql");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        // Seeded showtimes with price in [90000, 110000] and available_seats >= 1:
        // id=6: Cuộc Đua Cuối Cùng, Phòng 1, 2026-12-05 19:30:00, 110000 (seats=20)
        // id=2: Hành Tinh Cát Đỏ, Phòng 1, 2026-12-04 20:30:00, 100000 (seats=60)
        // id=10: price=95000 but available_seats=0 -> excluded!
        // id=7: Ngôi Nhà Trong Sương, Phòng 3, 2026-12-05 21:45:00, 90000 (seats=8)
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).keySet())
                .map(String::toLowerCase)
                .containsExactly("title", "room_name", "start_time", "price");

        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "price")).longValue())
                .containsExactly(110000L, 100000L, 90000L);
        assertThat(rows).extracting(r -> getIgnoreCase(r, "room_name"))
                .containsExactly("Phòng 1", "Phòng 1", "Phòng 3");
    }

    @Test
    void i3VeDaHuy() throws Exception {
        String sql = readSql("sql/intern/i3_ve_da_huy.sql");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).keySet())
                .map(String::toLowerCase)
                .containsExactly("booking_id", "full_name", "email", "title", "created_at");

        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "booking_id")).longValue())
                .containsExactly(8L, 3L);
        assertThat(rows).extracting(r -> getIgnoreCase(r, "full_name"))
                .containsExactly("Phạm Thu Dung", "Nguyễn Văn An");
        assertThat(rows).extracting(r -> getIgnoreCase(r, "title"))
                .containsExactly("Ba Chàng Ngốc Ở Đà Lạt", "Hành Tinh Cát Đỏ");
    }

    @Test
    void f1PromotionsTableAndConstraints() throws Exception {
        String ddl = readSql("sql/fresher/f1_promotions.sql");
        jdbcTemplate.execute("DROP TABLE IF EXISTS promotions");
        try {
            jdbcTemplate.execute(ddl);

            // Valid: movie_id NULL, omitted created_at, boundary discount 50
            jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, movie_id, valid_from, valid_to) "
                            + "VALUES ('SALE50', 50, NULL, DATE '2026-12-01', DATE '2026-12-31')");
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT id, code, discount_percent, movie_id, valid_from, valid_to, created_at "
                            + "FROM promotions WHERE code = 'SALE50'");
            assertThat(getIgnoreCase(row, "id")).isNotNull();
            assertThat(getIgnoreCase(row, "created_at")).isInstanceOf(Timestamp.class);

            // Valid: existing movie_id, discount 1, valid_to == valid_from
            jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, movie_id, valid_from, valid_to) "
                            + "VALUES ('DAY1', 1, 1, DATE '2026-12-10', DATE '2026-12-10')");

            // Invalid: duplicate code
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES ('SALE50', 10, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: NULL code
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES (NULL, 10, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: code longer than 20 chars
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES ('123456789012345678901', 10, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: discount_percent = 0
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES ('ZERO', 0, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: discount_percent = 51
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES ('OVER50', 51, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: non-existent movie_id FK
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, movie_id, valid_from, valid_to) "
                            + "VALUES ('BADFK', 10, 9999, DATE '2026-12-01', DATE '2026-12-02')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: valid_to < valid_from
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to) "
                            + "VALUES ('BADDATE', 10, DATE '2026-12-10', DATE '2026-12-09')"))
                    .isInstanceOf(DataAccessException.class);

            // Invalid: explicit NULL created_at
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO promotions (code, discount_percent, valid_from, valid_to, created_at) "
                            + "VALUES ('NULLTS', 10, DATE '2026-12-01', DATE '2026-12-02', NULL)"))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            jdbcTemplate.execute("DROP TABLE IF EXISTS promotions");
        }
    }

    @Test
    void f2DoanhThuTheoPhong() throws Exception {
        // Insert an extra empty room (0 showtimes) to ensure LEFT JOIN returns 0, not NULL or missing
        jdbcTemplate.update("INSERT INTO rooms (name, total_seats) VALUES ('Phòng VIP Trống', 40)");

        String sql = readSql("sql/fresher/f2_doanh_thu_theo_phong.sql");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        assertThat(rows).hasSize(5);
        assertThat(rows.get(0).keySet())
                .map(String::toLowerCase)
                .containsExactly("room_name", "so_suat", "doanh_thu");

        // Phòng IMAX (id=4): showtimes 1,4,11,14 (4 showtimes); confirmed bookings: 216000+480000+324000+234000 = 1254000
        // Phòng 1 (id=1): showtimes 2,6,9,13 (4 showtimes); confirmed bookings: 550000+540000 = 1090000 (cancelled 180000, 80000 excluded)
        // Phòng 3 (id=3): showtimes 3,7,12 (3 showtimes); confirmed bookings: 67500+150000+54000+180000 = 451500
        // Phòng 2 (id=2): showtimes 5,8,10 (3 showtimes); confirmed bookings: 150000+95000+170000 = 415000
        // Phòng VIP Trống: 0 showtimes, 0 revenue
        assertThat(rows).extracting(r -> getIgnoreCase(r, "room_name"))
                .containsExactly("Phòng IMAX", "Phòng 1", "Phòng 3", "Phòng 2", "Phòng VIP Trống");
        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "so_suat")).longValue())
                .containsExactly(4L, 4L, 3L, 3L, 0L);
        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "doanh_thu")).longValue())
                .containsExactly(1254000L, 1090000L, 451500L, 415000L, 0L);
    }

    @Test
    void f3PhimBanChay() throws Exception {
        String sql = readSql("sql/fresher/f3_phim_ban_chay.sql");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).keySet())
                .map(String::toLowerCase)
                .containsExactly("title", "so_luot_dat", "tong_ve");

        assertThat(rows).extracting(r -> getIgnoreCase(r, "title"))
                .containsExactly("Biệt Đội Sấm Sét", "Hành Tinh Cát Đỏ", "Nụ Cười Mùa Thu");
        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "so_luot_dat")).longValue())
                .containsExactly(3L, 2L, 2L);
        assertThat(rows).extracting(r -> ((Number) getIgnoreCase(r, "tong_ve")).longValue())
                .containsExactly(9L, 8L, 3L);
    }

    private Object getIgnoreCase(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
