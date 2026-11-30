package tr.edu.etu.bil372.health.admin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tr.edu.etu.bil372.health.common.Rows;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Yönetici: Takvim Yönetimi (/admin/schedules). Sahibi: Zeynep.
 * Ara rapor Bölüm 8: doktorlar için randevu slotu oluşturma.
 *
 * <pre>
 * Slot açma (toplu)
 *   BEGIN
 *     SELECT ... FROM Doctor WHERE person_id = ?            -- doktor var mı?
 *     WITH cand AS (generate_series ile gün × 15 dk aday slotlar, hafta sonu ve geçmiş hariç),
 *          ins  AS (INSERT INTO DoctorSchedule SELECT ... FROM cand
 *                   ON CONFLICT (doctor_id, slot_start) DO NOTHING RETURNING 1)
 *     SELECT count(cand), count(ins)                         -- "N açıldı, M zaten vardı"
 *   COMMIT
 * </pre>
 * Slotlar tek bir INSERT ... SELECT ile, kümesel olarak eklenir (satır satır INSERT yok).
 * Var olan slotla çakışma UNIQUE (doctor_id, slot_start) kısıtına dayanır: ON CONFLICT DO NOTHING
 * o slotu atlar, gerisi eklenir. Alternatif (çakışmada tamamını ROLLBACK) yöneticiyi her seferinde
 * aralığı elle daraltmaya zorlayacağı için seçilmedi. Aynı anda iki yönetici aynı aralığı açsa bile
 * UNIQUE kısıtı sayesinde çift slot oluşmaz.
 *
 * <pre>
 * Slot kapatma (silme)
 *   BEGIN
 *     SELECT ... FROM DoctorSchedule WHERE slot_id = ? FOR UPDATE   -- slotu kilitle
 *     (gelecekte mi? hiç randevu kaydı yok mu? değilse ROLLBACK)
 *     DELETE FROM DoctorSchedule WHERE slot_id = ?
 *   COMMIT
 * </pre>
 * Kilit, randevu alma (TX1) ile yarışı önler: TX1 de slotu FOR UPDATE ile kilitler. Önce hasta
 * kilidi alırsa silme bekler, ardından randevuyu görür ve reddeder; önce silme kilidi alırsa
 * hastanın işlemi slotu bulamaz. İptal edilmiş randevusu olan slot da silinmez: Appointment.slot_id
 * ON DELETE RESTRICT ile bağlıdır, randevu geçmişi korunur.
 */
@Controller
public class ScheduleController {

    static final int SLOT_MINUTES = 15;
    static final int MAX_DAYS = 62;                       // tek seferde en fazla ~2 ay
    static final LocalTime EARLIEST = LocalTime.of(7, 0);
    static final LocalTime LATEST = LocalTime.of(20, 0);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final Tx tx;

    public ScheduleController(Tx tx) {
        this.tx = tx;
    }

    // ------------------------------------------------------------------
    // Liste: seçilen doktorun seçilen günü + slot açma formu
    // ------------------------------------------------------------------
    @GetMapping("/admin/schedules")
    public String list(@RequestParam(required = false) Integer doctor,
                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                       Model model) throws SQLException {
        LocalDate day = date != null ? date : LocalDate.now();
        tx.read(conn -> {
            model.addAttribute("doctorsByInstitution", doctorsByInstitution(conn));
            if (doctor != null) {
                model.addAttribute("doc", doctorInfo(conn, doctor));
                // Günün slotları v_doctor_schedule'dan (boşlar dahil). has_history: slotta iptal
                // edilmiş randevu kaydı var mı? (varsa RESTRICT nedeniyle silinemez)
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT ds.slot_id, ds.slot_start, ds.slot_end, ds.is_available,
                               ds.appointment_id, ds.status, ds.patient_first_name, ds.patient_last_name,
                               ds.slot_start <= LOCALTIMESTAMP AS is_past,
                               EXISTS (SELECT 1 FROM Appointment a WHERE a.slot_id = ds.slot_id) AS has_history
                          FROM v_doctor_schedule ds
                         WHERE ds.doctor_id = ? AND ds.slot_start >= ? AND ds.slot_start < ?
                         ORDER BY ds.slot_start
                        """)) {
                    ps.setInt(1, doctor);
                    ps.setObject(2, day);
                    ps.setObject(3, day.plusDays(1));
                    List<Map<String, Object>> slots = Rows.list(ps);
                    model.addAttribute("slots", slots);
                    model.addAttribute("emptyCount", slots.stream().filter(s -> s.get("appointment_id") == null).count());
                }
            }
            return null;
        });
        model.addAttribute("doctor", doctor);
        model.addAttribute("day", day);
        model.addAttribute("isToday", day.equals(LocalDate.now()));
        model.addAttribute("slotMinutes", SLOT_MINUTES);
        model.addAttribute("maxDays", MAX_DAYS);
        return "admin/schedules";
    }

    // ------------------------------------------------------------------
    // Slot açma (toplu)
    // ------------------------------------------------------------------
    @PostMapping("/admin/schedules")
    public String create(@RequestParam int doctor, @RequestParam String fromDate, @RequestParam String toDate,
                         @RequestParam String fromTime, @RequestParam String toTime,
                         RedirectAttributes flash) {
        LocalDate[] first = {LocalDate.now()};
        try {
            long[] counts = tx.run("Slot açma", conn -> {
                // 1. Doğrulama
                LocalDate from = parseDate(fromDate, "Başlangıç tarihi");
                LocalDate to = parseDate(toDate, "Bitiş tarihi");
                LocalTime start = parseTime(fromTime, "Başlangıç saati");
                LocalTime end = parseTime(toTime, "Bitiş saati");
                if (from.isBefore(LocalDate.now())) throw new UserException("Geçmiş bir güne slot açılamaz.");
                if (to.isBefore(from)) throw new UserException("Bitiş tarihi başlangıçtan önce olamaz.");
                if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS)
                    throw new UserException("Tek seferde en fazla " + MAX_DAYS + " günlük slot açılabilir.");
                if (!end.isAfter(start)) throw new UserException("Bitiş saati başlangıç saatinden sonra olmalı.");
                if (start.isBefore(EARLIEST) || end.isAfter(LATEST))
                    throw new UserException("Poliklinik saatleri " + EARLIEST + "–" + LATEST + " arasında olmalı.");
                if (start.getMinute() % SLOT_MINUTES != 0 || end.getMinute() % SLOT_MINUTES != 0)
                    throw new UserException("Saatler " + SLOT_MINUTES + " dakikanın katı olmalı (ör. 09:00, 12:15).");
                first[0] = from;

                // 2. Doktor var mı?
                if (doctorInfo(conn, doctor) == null) throw new UserException("Doktor bulunamadı.");

                // 3. Aday slotlar + toplu INSERT (tek ifade).
                //    d: aralıktaki günler; t: o gün start..end-15dk arası 15'er dakika.
                //    isodow 6-7 = Cumartesi-Pazar atlanır; bugünün geçmiş saatleri de atlanır.
                String sql = """
                    WITH cand AS (
                        SELECT t AS slot_start
                          FROM generate_series(CAST(? AS DATE), CAST(? AS DATE), INTERVAL '1 day') AS g(d)
                         CROSS JOIN LATERAL generate_series(
                                   CAST(g.d AS DATE) + CAST(? AS TIME),
                                   CAST(g.d AS DATE) + CAST(? AS TIME) - make_interval(mins => ?),
                                   make_interval(mins => ?)) AS t
                         WHERE EXTRACT(ISODOW FROM g.d) < 6
                           AND t > LOCALTIMESTAMP
                    ), ins AS (
                        INSERT INTO DoctorSchedule (doctor_id, slot_start, slot_end)
                        SELECT ?, slot_start, slot_start + make_interval(mins => ?)
                          FROM cand
                        ON CONFLICT (doctor_id, slot_start) DO NOTHING
                        RETURNING 1
                    )
                    SELECT (SELECT COUNT(*) FROM cand), (SELECT COUNT(*) FROM ins)
                    """;
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setObject(1, from);
                    ps.setObject(2, to);
                    ps.setObject(3, start);
                    ps.setObject(4, end);
                    ps.setInt(5, SLOT_MINUTES);
                    ps.setInt(6, SLOT_MINUTES);
                    ps.setInt(7, doctor);
                    ps.setInt(8, SLOT_MINUTES);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        long candidates = rs.getLong(1);
                        if (candidates == 0)
                            throw new UserException("Seçilen aralıkta açılabilecek slot yok (yalnızca hafta sonu ya da geçmiş saatler).");
                        return new long[]{candidates, rs.getLong(2)};
                    }
                }
            });
            long existing = counts[0] - counts[1];
            flash.addFlashAttribute("success", counts[1] + " slot açıldı"
                    + (existing > 0 ? ", " + existing + " slot zaten vardı (atlandı)" : "") + ". (COMMIT)");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e) + " İşlem geri alındı (ROLLBACK).");
        }
        return "redirect:/admin/schedules?doctor=" + doctor + "&date=" + first[0];
    }

    // ------------------------------------------------------------------
    // Slot kapatma: yalnızca gelecekteki ve hiç randevu kaydı olmayan slot
    // ------------------------------------------------------------------
    @PostMapping("/admin/schedules/{slotId}/delete")
    public String delete(@PathVariable int slotId, RedirectAttributes flash) {
        Object[] back = {null, LocalDate.now()};   // yönlendirme için doktor ve gün
        try {
            String when = tx.run("Slot kapatma", conn -> {
                // 1) Slotu kilitle (randevu alma da aynı satırı FOR UPDATE ile kilitler)
                Map<String, Object> s;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT doctor_id, slot_start FROM DoctorSchedule WHERE slot_id = ? FOR UPDATE")) {
                    ps.setInt(1, slotId);
                    s = Rows.one(ps);
                }
                if (s == null) throw new UserException("Slot bulunamadı.");
                LocalDateTime start = ((Timestamp) s.get("slot_start")).toLocalDateTime();
                back[0] = s.get("doctor_id");
                back[1] = start.toLocalDate();

                // 2) Kurallar
                if (!start.isAfter(LocalDateTime.now())) throw new UserException("Geçmiş bir slot silinemez.");
                Map<String, Object> appts;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT COUNT(*) FILTER (WHERE status <> 'IPTAL') AS active,
                               COUNT(*)                                   AS total
                          FROM Appointment WHERE slot_id = ?
                        """)) {
                    ps.setInt(1, slotId);
                    appts = Rows.one(ps);
                }
                if ((Long) appts.get("active") > 0)
                    throw new UserException("Slot dolu: önce hastanın randevusu iptal edilmeli.");
                if ((Long) appts.get("total") > 0)
                    throw new UserException("Bu slotta iptal edilmiş randevu kaydı var; randevu geçmişi korunduğu için "
                            + "slot silinemez (ON DELETE RESTRICT).");

                // 3) Sil
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM DoctorSchedule WHERE slot_id = ?")) {
                    ps.setInt(1, slotId);
                    ps.executeUpdate();
                }
                return start.format(WHEN);
            });
            flash.addFlashAttribute("success", when + " slotu kapatıldı. (COMMIT)");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e) + " İşlem geri alındı (ROLLBACK).");
        }
        return back[0] == null ? "redirect:/admin/schedules"
                : "redirect:/admin/schedules?doctor=" + back[0] + "&date=" + back[1];
    }

    // ------------------------------------------------------------------
    private static Map<String, Object> doctorInfo(Connection conn, int doctorId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT d.person_id, d.title, p.first_name, p.last_name,
                       i.name AS institution_name, dep.name AS department_name
                  FROM Doctor d
                  JOIN Person p       ON p.person_id       = d.person_id
                  JOIN Institution i  ON i.institution_id  = d.institution_id
                  JOIN Department dep ON dep.department_id = d.department_id
                 WHERE d.person_id = ?
                """)) {
            ps.setInt(1, doctorId);
            return Rows.one(ps);
        }
    }

    /** Doktor seçim listesi, kurum başlıkları altında (DoctorController.pairsByInstitution gibi). */
    private static Map<String, List<Map<String, Object>>> doctorsByInstitution(Connection conn) throws SQLException {
        String sql = """
            SELECT d.person_id, d.title, p.first_name, p.last_name,
                   i.name AS institution_name, i.city, dep.name AS department_name
              FROM Doctor d
              JOIN Person p       ON p.person_id       = d.person_id
              JOIN Institution i  ON i.institution_id  = d.institution_id
              JOIN Department dep ON dep.department_id = d.department_id
             ORDER BY i.city, i.name, dep.name, p.last_name, p.first_name
            """;
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Map<String, Object> r : Rows.list(ps)) {
                String key = r.get("institution_name") + " (" + r.get("city") + ")";
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
            }
        }
        return groups;
    }

    private static LocalDate parseDate(String raw, String label) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new UserException(label + " geçersiz.");
        }
    }

    private static LocalTime parseTime(String raw, String label) {
        try {
            return LocalTime.parse(raw);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new UserException(label + " geçersiz.");
        }
    }
}
