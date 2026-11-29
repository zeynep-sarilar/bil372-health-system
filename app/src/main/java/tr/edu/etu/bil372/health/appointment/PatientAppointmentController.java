package tr.edu.etu.bil372.health.appointment;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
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
 * Hasta menüleri: Randevu Al (TX1) ve Randevularım (TX2: iptal).
 *
 * <pre>
 * TX1 — Randevu alma
 *   BEGIN
 *     SELECT ... FROM DoctorSchedule WHERE slot_id = ? FOR UPDATE   -- slotu kilitle
 *     (slot boş ve gelecekte mi? değilse ROLLBACK)
 *     UPDATE DoctorSchedule SET is_available = false
 *     INSERT INTO Appointment (..., 'ALINDI')
 *   COMMIT
 *
 * TX2 — Randevu iptali
 *   BEGIN
 *     SELECT ... FROM Appointment ⨝ DoctorSchedule
 *      WHERE appointment_id = ? AND patient_id = ? FOR UPDATE      -- randevuyu ve slotu kilitle
 *     (randevu bu hastanın mı, ALINDI mı, saati gelmemiş mi? değilse ROLLBACK)
 *     UPDATE Appointment SET status = 'IPTAL', cancelled_at = now
 *     UPDATE DoctorSchedule SET is_available = true                 -- slot yeniden açılır
 *   COMMIT
 * </pre>
 *
 * Neden FOR UPDATE? İki hasta aynı slotu aynı anda alırsa ikisi de "boş" görüp randevu
 * ekleyebilirdi. FOR UPDATE ile ikinci transaction, birincinin kilidi bırakmasını (COMMIT ya da
 * ROLLBACK) bekler; sonra slotu dolu görür ve reddedilir. Kod bir hata yapsa bile şemadaki
 * partial unique index (uq_appointment_active_slot: slot başına en fazla bir aktif randevu)
 * ikinci randevuyu engeller; o durumda da transaction ROLLBACK olur.
 * Demo: app/demo/tx1_concurrency.py aynı slota aynı anda birkaç istek gönderir.
 *
 * Kilit view üzerinden değil, doğrudan DoctorSchedule tablosunda alınır: v_available_slots
 * üzerinden alınsaydı JOIN'deki Doctor/Person/Institution satırları da kilitlenirdi.
 *
 * Her sorgu PreparedStatement'tır; kullanıcıdan gelen değerler (slotId, il, ...) SQL metnine
 * eklenmez, ? parametresi olarak bağlanır (SQL injection'a karşı).
 *
 * "Kendi kaydı" kuralı: uygulama veritabanına superuser ile bağlandığı için RLS devreye
 * girmez; her sorgu oturumdaki hastanın person_id'siyle süzülür (WHERE patient_id = ?).
 */
@Controller
public class PatientAppointmentController {

    static final int SLOT_LIMIT = 50;
    static final int PAST_LIMIT = 50;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final Tx tx;

    public PatientAppointmentController(Tx tx) {
        this.tx = tx;
    }

    private static int me(HttpSession session) {
        return ((CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY)).personId();
    }

    // ------------------------------------------------------------------
    // Randevu Al: il → poliklinik → (isteğe bağlı) doktor seçilir, boş slotlar listelenir.
    // Yalnızca okuma (tx.read). Liste v_available_slots'tan gelir.
    // ------------------------------------------------------------------
    @GetMapping("/patient/appointments/new")
    public String search(@RequestParam(required = false) String city,
                         @RequestParam(required = false) Integer departmentId,
                         @RequestParam(required = false) Integer doctorId,
                         Model model) throws SQLException {
        String c = (city == null || city.isBlank()) ? null : city;
        model.addAttribute("city", c);
        model.addAttribute("departmentId", departmentId);
        model.addAttribute("doctorId", doctorId);

        tx.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT DISTINCT city FROM Institution ORDER BY city")) {
                model.addAttribute("cities", Rows.list(ps));
            }
            if (c != null) {
                // Yalnızca o ilde hizmet veren poliklinikler
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT DISTINCT dep.department_id, dep.name
                          FROM InstitutionDepartment idp
                          JOIN Institution i  ON i.institution_id  = idp.institution_id
                          JOIN Department dep ON dep.department_id = idp.department_id
                         WHERE i.city = ?
                         ORDER BY dep.name
                        """)) {
                    ps.setString(1, c);
                    model.addAttribute("departments", Rows.list(ps));
                }
            }
            if (c != null && departmentId != null) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT d.person_id, d.title, p.first_name, p.last_name, i.name AS institution_name
                          FROM Doctor d
                          JOIN Person p      ON p.person_id      = d.person_id
                          JOIN Institution i ON i.institution_id = d.institution_id
                         WHERE i.city = ? AND d.department_id = ?
                         ORDER BY p.first_name, p.last_name
                        """)) {
                    ps.setString(1, c);
                    ps.setInt(2, departmentId);
                    model.addAttribute("doctors", Rows.list(ps));
                }
                // doctorId = 0: "tüm doktorlar" (NULL parametresinin türü belirsiz olduğu için 0 kullanılır)
                int doc = doctorId == null ? 0 : doctorId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT slot_id, slot_start, slot_end, doctor_id, doctor_title,
                               doctor_first_name, doctor_last_name, department_name,
                               institution_name, district
                          FROM v_available_slots
                         WHERE city = ? AND department_id = ? AND (? = 0 OR doctor_id = ?)
                         ORDER BY slot_start, doctor_last_name
                         LIMIT ?
                        """)) {
                    ps.setString(1, c);
                    ps.setInt(2, departmentId);
                    ps.setInt(3, doc);
                    ps.setInt(4, doc);
                    ps.setInt(5, SLOT_LIMIT);
                    model.addAttribute("slots", Rows.list(ps));
                }
            }
            return null;
        });
        model.addAttribute("slotLimit", SLOT_LIMIT);
        return "patient/appointment_new";
    }

    // ------------------------------------------------------------------
    // TX1 — Randevu alma
    // ------------------------------------------------------------------
    @PostMapping("/patient/appointments")
    public String book(@RequestParam int slotId, HttpSession session, RedirectAttributes flash) {
        int patientId = me(session);
        try {
            String when = tx.run("Randevu alma (TX1)", conn -> {
                // 1) Slotu kilitle. Aynı slotu almaya çalışan ikinci transaction burada bekler.
                Map<String, Object> slot;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT slot_id, slot_start, is_available
                          FROM DoctorSchedule
                         WHERE slot_id = ?
                           FOR UPDATE
                        """)) {
                    ps.setInt(1, slotId);
                    slot = Rows.one(ps);
                }
                if (slot == null) {
                    throw new UserException("Seçilen randevu saati bulunamadı.");
                }

                // 2) Kilit alındıktan sonra yeniden kontrol: beklerken başkası almış olabilir.
                if (!(Boolean) slot.get("is_available")) {
                    throw new UserException("Bu saat az önce başka bir hasta tarafından alındı.");
                }
                LocalDateTime start = ((Timestamp) slot.get("slot_start")).toLocalDateTime();
                if (!start.isAfter(LocalDateTime.now())) {
                    throw new UserException("Saati geçmiş bir slota randevu alınamaz.");
                }

                // 3) Slotu dolu işaretle ve randevuyu ekle (iki tablo, tek transaction).
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE DoctorSchedule SET is_available = false WHERE slot_id = ?")) {
                    ps.setInt(1, slotId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO Appointment (patient_id, slot_id, status, created_at)
                        VALUES (?, ?, 'ALINDI', LOCALTIMESTAMP(0))
                        """)) {
                    ps.setInt(1, patientId);
                    ps.setInt(2, slotId);
                    ps.executeUpdate();
                }
                return start.format(WHEN);
            });
            flash.addFlashAttribute("success", "Randevunuz alındı: " + when + " (COMMIT).");
            return "redirect:/patient/appointments";
        } catch (Exception e) {
            flash.addFlashAttribute("error", explain(e) + " İşlem geri alındı (ROLLBACK).");
            return "redirect:/patient/appointments/new";
        }
    }

    // ------------------------------------------------------------------
    // Randevularım: gelecekteki aktif randevular (iptal edilebilir) ve geçmiş/iptal edilmişler.
    // v_appointment_detail, idx_appointment_patient_status indeksini kullanır.
    // ------------------------------------------------------------------
    @GetMapping("/patient/appointments")
    public String list(HttpSession session, Model model) throws SQLException {
        int patientId = me(session);
        tx.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT appointment_id, slot_start, status, doctor_title, doctor_first_name,
                           doctor_last_name, department_name, institution_name, city
                      FROM v_appointment_detail
                     WHERE patient_id = ? AND status = 'ALINDI' AND slot_start > LOCALTIMESTAMP
                     ORDER BY slot_start
                    """)) {
                ps.setInt(1, patientId);
                model.addAttribute("upcoming", Rows.list(ps));
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT appointment_id, slot_start, status, cancelled_at, doctor_title,
                           doctor_first_name, doctor_last_name, department_name, institution_name, city
                      FROM v_appointment_detail
                     WHERE patient_id = ? AND NOT (status = 'ALINDI' AND slot_start > LOCALTIMESTAMP)
                     ORDER BY slot_start DESC
                     LIMIT ?
                    """)) {
                ps.setInt(1, patientId);
                ps.setInt(2, PAST_LIMIT);
                model.addAttribute("past", Rows.list(ps));
            }
            return null;
        });
        model.addAttribute("pastLimit", PAST_LIMIT);
        return "patient/appointments";
    }

    // ------------------------------------------------------------------
    // TX2 — Randevu iptali
    // ------------------------------------------------------------------
    @PostMapping("/patient/appointments/{appointmentId}/cancel")
    public String cancel(@PathVariable int appointmentId, HttpSession session, RedirectAttributes flash) {
        int patientId = me(session);
        try {
            String when = tx.run("Randevu iptali (TX2)", conn -> {
                // 1) Randevuyu ve slotunu kilitle. patient_id koşulu: hasta yalnızca kendi randevusunu iptal eder.
                Map<String, Object> a;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT a.status, a.slot_id, s.slot_start
                          FROM Appointment a
                          JOIN DoctorSchedule s ON s.slot_id = a.slot_id
                         WHERE a.appointment_id = ? AND a.patient_id = ?
                           FOR UPDATE OF a, s
                        """)) {
                    ps.setInt(1, appointmentId);
                    ps.setInt(2, patientId);
                    a = Rows.one(ps);
                }
                if (a == null) {
                    throw new UserException("Randevu bulunamadı.");
                }

                // 2) Kurallar
                if (!"ALINDI".equals(a.get("status"))) {
                    throw new UserException("Yalnızca alınmış (ALINDI) randevular iptal edilebilir.");
                }
                LocalDateTime start = ((Timestamp) a.get("slot_start")).toLocalDateTime();
                if (!start.isAfter(LocalDateTime.now())) {
                    throw new UserException("Saati geçmiş bir randevu iptal edilemez.");
                }

                // 3) Randevuyu iptal et ve slotu yeniden aç (iki tablo, tek transaction).
                //    cancelled_at doldurulur: CHECK (status = 'IPTAL') = (cancelled_at IS NOT NULL)
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE Appointment SET status = 'IPTAL', cancelled_at = LOCALTIMESTAMP(0)
                         WHERE appointment_id = ?
                        """)) {
                    ps.setInt(1, appointmentId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE DoctorSchedule SET is_available = true WHERE slot_id = ?")) {
                    ps.setInt(1, (Integer) a.get("slot_id"));
                    ps.executeUpdate();
                }
                return start.format(WHEN);
            });
            flash.addFlashAttribute("success", when + " randevunuz iptal edildi, saat yeniden alınabilir (COMMIT).");
        } catch (Exception e) {
            flash.addFlashAttribute("error", explain(e) + " İşlem geri alındı (ROLLBACK).");
        }
        return "redirect:/patient/appointments";
    }

    /** Randevuya özgü hataları anlaşılır hâle getirir; gerisini SqlErrors'a bırakır. */
    private static String explain(Exception e) {
        if (e instanceof SQLException sql && "23505".equals(sql.getSQLState())
                && String.valueOf(sql.getMessage()).contains("uq_appointment_active_slot")) {
            // Güvenlik ağı: FOR UPDATE'e rağmen ikinci aktif randevu eklenmeye çalışılırsa
            return "Bu saat başka bir hasta tarafından alındı (slot başına tek aktif randevu kuralı).";
        }
        return SqlErrors.message(e);
    }
}
