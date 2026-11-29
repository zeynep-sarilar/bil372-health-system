package tr.edu.etu.bil372.health.appointment;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
import tr.edu.etu.bil372.health.common.CurrentUser;
import tr.edu.etu.bil372.health.common.Rows;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Doktor menüsü: Günlük Randevular.
 *
 * Doktorun seçilen günkü TÜM slotları (boş olanlar dahil) v_doctor_schedule'dan gelir.
 * Muayene Kaydı sayfasından (visit modülü) farkı: boş slotları ve günün özetini gösterir,
 * gelmeyen hastayı GELMEDI olarak işaretler. Muayene açma (→ TAMAMLANDI) visit modülündedir;
 * bu sayfa oraya bağlantı verir.
 *
 * <pre>
 * Gelmedi işaretleme
 *   BEGIN
 *     SELECT ... FROM Appointment ⨝ DoctorSchedule
 *      WHERE appointment_id = ? AND doctor_id = ? FOR UPDATE OF a   -- randevuyu kilitle
 *     (bu doktorun mu, ALINDI mı, saati geçmiş mi? değilse ROLLBACK)
 *     UPDATE Appointment SET status = 'GELMEDI'
 *   COMMIT
 * </pre>
 * Kilit, aynı randevunun aynı anda hem muayeneye açılmasını (visit modülü de randevuyu
 * FOR UPDATE ile kilitler) hem GELMEDI işaretlenmesini engeller. Slot dolu kalır:
 * GELMEDI aktif bir durumdur (uq_appointment_active_slot yalnızca IPTAL'i hariç tutar).
 */
@Controller
public class DoctorAppointmentController {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final Tx tx;

    public DoctorAppointmentController(Tx tx) {
        this.tx = tx;
    }

    private static int me(HttpSession session) {
        return ((CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY)).personId();
    }

    @GetMapping("/doctor/appointments")
    public String day(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                      HttpSession session, Model model) throws SQLException {
        int doctorId = me(session);
        LocalDate day = date != null ? date : LocalDate.now();
        // Günün slotları: UNIQUE (doctor_id, slot_start) indeksi; aktif randevuya bağlanırken
        // uq_appointment_active_slot (bkz. db/perf/appointment_index_perf.sql, P2).
        List<Map<String, Object>> slots = tx.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT ds.slot_id, ds.slot_start, ds.slot_end, ds.is_available,
                           ds.appointment_id, ds.status, ds.patient_first_name, ds.patient_last_name,
                           v.visit_id,
                           ds.slot_start <= LOCALTIMESTAMP AS is_past
                      FROM v_doctor_schedule ds
                      LEFT JOIN Visit v ON v.appointment_id = ds.appointment_id
                     WHERE ds.doctor_id = ? AND ds.slot_start >= ? AND ds.slot_start < ?
                     ORDER BY ds.slot_start
                    """)) {
                ps.setInt(1, doctorId);
                ps.setObject(2, day);
                ps.setObject(3, day.plusDays(1));
                return Rows.list(ps);
            }
        });

        // Günün özeti
        long empty = slots.stream().filter(s -> s.get("appointment_id") == null).count();
        model.addAttribute("total", slots.size());
        model.addAttribute("empty", empty);
        model.addAttribute("waiting", count(slots, "ALINDI"));
        model.addAttribute("done", count(slots, "TAMAMLANDI"));
        model.addAttribute("noShow", count(slots, "GELMEDI"));
        model.addAttribute("slots", slots);
        model.addAttribute("day", day);
        model.addAttribute("isToday", day.equals(LocalDate.now()));
        return "doctor/appointments";
    }

    private static long count(List<Map<String, Object>> slots, String status) {
        return slots.stream().filter(s -> status.equals(s.get("status"))).count();
    }

    // ------------------------------------------------------------------
    // Gelmedi işaretleme
    // ------------------------------------------------------------------
    @PostMapping("/doctor/appointments/{appointmentId}/no-show")
    public String noShow(@PathVariable int appointmentId, HttpSession session, RedirectAttributes flash) {
        int doctorId = me(session);
        LocalDate[] day = {LocalDate.now()};
        try {
            String patient = tx.run("Gelmedi işaretleme", conn -> {
                // 1) Randevuyu kilitle. doctor_id koşulu: doktor yalnızca kendi randevusunu işaretler.
                Map<String, Object> a;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT a.status, s.slot_start, p.first_name || ' ' || p.last_name AS patient_name
                          FROM Appointment a
                          JOIN DoctorSchedule s ON s.slot_id = a.slot_id
                          JOIN Person p         ON p.person_id = a.patient_id
                         WHERE a.appointment_id = ? AND s.doctor_id = ?
                           FOR UPDATE OF a
                        """)) {
                    ps.setInt(1, appointmentId);
                    ps.setInt(2, doctorId);
                    a = Rows.one(ps);
                }
                if (a == null) {
                    throw new UserException("Randevu bulunamadı.");
                }
                LocalDateTime start = ((Timestamp) a.get("slot_start")).toLocalDateTime();
                day[0] = start.toLocalDate();

                // 2) Kurallar
                if (!"ALINDI".equals(a.get("status"))) {
                    throw new UserException("Yalnızca bekleyen (ALINDI) randevular GELMEDI olarak işaretlenebilir.");
                }
                if (start.isAfter(LocalDateTime.now())) {
                    throw new UserException("Saati gelmemiş bir randevu GELMEDI olarak işaretlenemez.");
                }

                // 3) İşaretle
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE Appointment SET status = 'GELMEDI' WHERE appointment_id = ?")) {
                    ps.setInt(1, appointmentId);
                    ps.executeUpdate();
                }
                return a.get("patient_name") + " (" + start.format(WHEN) + ")";
            });
            flash.addFlashAttribute("success", patient + " GELMEDI olarak işaretlendi (COMMIT).");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e) + " İşlem geri alındı (ROLLBACK).");
        }
        return "redirect:/doctor/appointments?date=" + day[0];
    }
}
