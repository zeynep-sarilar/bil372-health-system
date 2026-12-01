package tr.edu.etu.bil372.health.visit;

import jakarta.servlet.http.HttpSession;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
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
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Doktor menüsü: Muayene Kaydı.
 *  - Seçilen günün randevuları; ALINDI durumundaki randevu için muayene açma
 *  - Muayene açma transaction'ı: randevu kilitlenir (FOR UPDATE), Visit + Diagnosis eklenir,
 *    randevu TAMAMLANDI yapılır. Adımlardan biri başarısız olursa hepsi geri alınır.
 *  - Muayene ayrıntısı, sonradan tanı ekleme
 * Doktor yalnızca kendi randevu ve muayenelerini görür (her sorguda doctor_id = oturumdaki doktor).
 */
@Controller
public class DoctorVisitController {

    private final Tx tx;

    public DoctorVisitController(Tx tx) {
        this.tx = tx;
    }

    static int me(HttpSession session) {
        return ((CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY)).personId();
    }

    // ------------------------------------------------------------------
    // Gün listesi
    // ------------------------------------------------------------------

    @GetMapping("/doctor/visits")
    public String day(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                      HttpSession session, Model model) throws SQLException {
        int doctorId = me(session);
        LocalDate day = date != null ? date : LocalDate.now();
        Map<String, Object> data = tx.read(conn -> Map.of(
            // DoctorSchedule'daki UNIQUE (doctor_id, slot_start) indeksiyle günün slotları bulunur.
            "appointments", Rows.list(conn, """
                SELECT a.appointment_id, s.slot_start, a.status,
                       p.first_name || ' ' || p.last_name AS patient_name, v.visit_id
                  FROM DoctorSchedule s
                  JOIN Appointment a ON a.slot_id = s.slot_id AND a.status <> 'IPTAL'
                  JOIN Person p      ON p.person_id = a.patient_id
                  LEFT JOIN Visit v  ON v.appointment_id = a.appointment_id
                 WHERE s.doctor_id = ? AND s.slot_start >= ? AND s.slot_start < ?
                 ORDER BY s.slot_start
                """, doctorId, day, day.plusDays(1)),
            // idx_visit_doctor_date
            "recent", Rows.list(conn, """
                SELECT visit_id, visit_date, patient_name, diagnoses, prescription_count
                  FROM v_visit_history
                 WHERE doctor_id = ?
                 ORDER BY visit_date DESC
                 LIMIT 10
                """, doctorId)));
        model.addAllAttributes(data);
        model.addAttribute("day", day);
        return "doctor/visits";
    }

    // ------------------------------------------------------------------
    // Muayene açma
    // ------------------------------------------------------------------

    @GetMapping("/doctor/visits/new")
    public String newForm(@RequestParam int appointmentId, HttpSession session, Model model,
                          RedirectAttributes flash) throws SQLException {
        int doctorId = me(session);
        Map<String, Object> appt = tx.read(conn -> Rows.one(conn, """
            SELECT a.appointment_id, a.status, s.slot_start, a.patient_id,
                   p.first_name || ' ' || p.last_name AS patient_name, p.birth_date, p.gender,
                   pt.blood_type
              FROM Appointment a
              JOIN DoctorSchedule s ON s.slot_id = a.slot_id
              JOIN Person p         ON p.person_id = a.patient_id
              JOIN Patient pt       ON pt.person_id = a.patient_id
             WHERE a.appointment_id = ? AND s.doctor_id = ?
            """, appointmentId, doctorId));
        if (appt == null) {
            flash.addFlashAttribute("error", "Randevu bulunamadı.");
            return "redirect:/doctor/visits";
        }
        model.addAttribute("appt", appt);
        model.addAttribute("commonDiagnoses", tx.read(conn -> commonDiagnoses(conn, doctorId)));
        return "doctor/visit_new";
    }

    @PostMapping("/doctor/visits")
    public String create(@RequestParam int appointmentId,
                         @RequestParam(defaultValue = "") String complaint,
                         @RequestParam(defaultValue = "") String notes,
                         @RequestParam(name = "icdCode", required = false) List<String> icdCodes,
                         @RequestParam(name = "icdNote", required = false) List<String> icdNotes,
                         HttpSession session, RedirectAttributes flash) {
        int doctorId = me(session);
        try {
            int visitId = tx.run("Muayene kaydı", conn -> {
                List<String[]> diagnoses = pairs(icdCodes, icdNotes);
                // 1) Randevuyu kilitle. Aynı anda başka bir işlem (ör. "gelmedi" işaretleme ya da
                //    ikinci bir sekmeden muayene açma) bu satırı değiştiremez; COMMIT'e kadar bekler.
                Map<String, Object> a = Rows.one(conn, """
                    SELECT a.patient_id, a.status, s.doctor_id, d.institution_id
                      FROM Appointment a
                      JOIN DoctorSchedule s ON s.slot_id = a.slot_id
                      JOIN Doctor d         ON d.person_id = s.doctor_id
                     WHERE a.appointment_id = ?
                     FOR UPDATE OF a
                    """, appointmentId);
                if (a == null || (int) a.get("doctor_id") != doctorId) {
                    throw new UserException("Randevu bulunamadı.");
                }
                if (!"ALINDI".equals(a.get("status"))) {
                    throw new UserException("Bu randevu için muayene açılamaz (durum: " + a.get("status") + ").");
                }
                if (diagnoses.isEmpty()) {
                    throw new UserException("En az bir tanı girilmeli.");
                }

                // 2) Visit. patient/doctor/institution randevudan alınır; trg_visit_consistency yine denetler.
                int id;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO Visit (appointment_id, patient_id, doctor_id, institution_id,
                                           visit_date, complaint, notes)
                        VALUES (?, ?, ?, ?, LOCALTIMESTAMP(0), ?, ?)
                        RETURNING visit_id
                        """)) {
                    ps.setInt(1, appointmentId);
                    ps.setInt(2, (int) a.get("patient_id"));
                    ps.setInt(3, doctorId);
                    ps.setInt(4, (int) a.get("institution_id"));
                    ps.setString(5, blankToNull(complaint));
                    ps.setString(6, blankToNull(notes));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        id = rs.getInt(1);
                    }
                }

                // 3) Tanılar (toplu: addBatch / executeBatch)
                insertDiagnoses(conn, id, diagnoses);

                // 4) Randevu tamamlandı
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE Appointment SET status = 'TAMAMLANDI' WHERE appointment_id = ?")) {
                    ps.setInt(1, appointmentId);
                    ps.executeUpdate();
                }
                return id;
            });
            flash.addFlashAttribute("success", "Muayene kaydedildi, randevu TAMAMLANDI olarak işaretlendi.");
            return "redirect:/doctor/visits/" + visitId;
        } catch (Exception e) {
            flash.addFlashAttribute("error", sentence(diagnosisError(e)) + " Hiçbir değişiklik kaydedilmedi (ROLLBACK).");
            return "redirect:/doctor/visits/new?appointmentId=" + appointmentId;
        }
    }

    // ------------------------------------------------------------------
    // Muayene ayrıntısı ve tanı ekleme
    // ------------------------------------------------------------------

    @GetMapping("/doctor/visits/{visitId}")
    public String detail(@PathVariable int visitId, HttpSession session, Model model,
                         RedirectAttributes flash) throws SQLException {
        int doctorId = me(session);
        Map<String, Object> visit = tx.read(conn -> Rows.one(conn,
            "SELECT * FROM v_visit_history WHERE visit_id = ? AND doctor_id = ?", visitId, doctorId));
        if (visit == null) {
            flash.addFlashAttribute("error", "Muayene bulunamadı.");
            return "redirect:/doctor/visits";
        }
        model.addAttribute("visit", visit);
        model.addAttribute("diagnoses", tx.read(conn -> VisitQueries.diagnoses(conn, visitId)));
        model.addAttribute("prescriptions", tx.read(conn -> VisitQueries.prescriptionsOfVisit(conn, visitId)));
        model.addAttribute("commonDiagnoses", tx.read(conn -> commonDiagnoses(conn, doctorId)));
        return "doctor/visit_detail";
    }

    @PostMapping("/doctor/visits/{visitId}/diagnoses")
    public String addDiagnosis(@PathVariable int visitId, @RequestParam String icdCode,
                               @RequestParam(defaultValue = "") String icdNote,
                               HttpSession session, RedirectAttributes flash) {
        int doctorId = me(session);
        try {
            tx.run("Tanı ekleme", conn -> {
                if (Rows.one(conn, "SELECT 1 FROM Visit WHERE visit_id = ? AND doctor_id = ?",
                        visitId, doctorId) == null) {
                    throw new UserException("Muayene bulunamadı.");
                }
                List<String[]> one = pairs(List.of(icdCode), List.of(icdNote));
                if (one.isEmpty()) {
                    throw new UserException("ICD kodu boş olamaz.");
                }
                insertDiagnoses(conn, visitId, one);
                return null;
            });
            flash.addFlashAttribute("success", "Tanı eklendi.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", diagnosisError(e));
        }
        return "redirect:/doctor/visits/" + visitId;
    }

    // ------------------------------------------------------------------
    // Yardımcılar
    // ------------------------------------------------------------------

    /**
     * ICD kataloğu, doktorun en sık koyduğu tanılar başta olacak şekilde (formdaki öneri listesi).
     * Doktorun tanıları idx_visit_doctor_date + uq_diagnosis_visit_code ile bulunur.
     */
    static List<Map<String, Object>> commonDiagnoses(Connection conn, int doctorId) throws SQLException {
        return Rows.list(conn, """
            SELECT ic.icd_code, ic.name, coalesce(u.n, 0) AS n
              FROM IcdCode ic
              LEFT JOIN (SELECT dg.icd_code, count(*) AS n
                           FROM Visit v
                           JOIN Diagnosis dg ON dg.visit_id = v.visit_id
                          WHERE v.doctor_id = ?
                          GROUP BY dg.icd_code) u ON u.icd_code = ic.icd_code
             ORDER BY n DESC, ic.icd_code
            """, doctorId);
    }

    /** Tanıya özgü veritabanı hatalarını anlaşılır hâle getirir. */
    private static String diagnosisError(Exception e) {
        if (e instanceof SQLException s) {
            SQLException cause = s.getNextException() != null ? s.getNextException() : s;
            String msg = String.valueOf(cause.getMessage());
            if ("23503".equals(cause.getSQLState()) && msg.contains("icdcode")) {
                return "ICD kodu katalogda yok; listeden bir kod seçin (Diagnosis.icd_code -> IcdCode yabancı anahtarı).";
            }
            if ("23505".equals(cause.getSQLState()) && msg.contains("uq_diagnosis_visit_code")) {
                return "Bu tanı bu muayenede zaten var (aynı ICD kodu bir muayenede bir kez konur).";
            }
            return SqlErrors.message(cause);
        }
        return SqlErrors.message(e);
    }

    private static void insertDiagnoses(Connection conn, int visitId, List<String[]> diagnoses) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO Diagnosis (visit_id, icd_code, note) VALUES (?, ?, ?)")) {
            for (String[] d : diagnoses) {
                ps.setInt(1, visitId);
                ps.setString(2, d[0]);
                ps.setString(3, d[1]);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Formdaki (kod, not) satırları; kodu boş satırlar atlanır. Kod büyük harfe çevrilir. */
    private static List<String[]> pairs(List<String> codes, List<String> notes) {
        List<String[]> out = new ArrayList<>();
        if (codes == null) return out;
        for (int i = 0; i < codes.size(); i++) {
            String code = codes.get(i) == null ? "" : codes.get(i).trim().toUpperCase();
            if (code.isEmpty()) continue;
            if (code.length() > 10) throw new UserException("ICD kodu en fazla 10 karakter olabilir: " + code);
            String note = notes != null && i < notes.size() ? blankToNull(notes.get(i)) : null;
            out.add(new String[]{code, note});
        }
        return out;
    }

    /** Mesajın sonuna nokta koyar (trigger mesajları noktasız). */
    static String sentence(String s) {
        return s.endsWith(".") ? s : s + ".";
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
