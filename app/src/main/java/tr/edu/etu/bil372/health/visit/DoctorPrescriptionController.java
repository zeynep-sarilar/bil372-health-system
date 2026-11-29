package tr.edu.etu.bil372.health.visit;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Doktor menüsü: Reçete Yaz — transaction senaryosu TX3.
 *
 * <pre>
 *   BEGIN
 *     SELECT ... FROM Visit WHERE visit_id = ? FOR SHARE     -- muayene var mı, bu doktorun mu
 *     SELECT nextval(...)                                    -- reçete numarası için id
 *     INSERT INTO Prescription ...
 *     INSERT INTO PrescriptionItem ... (her ilaç; executeBatch)
 *   COMMIT                         -- burada ertelenmiş "boş reçete olmaz" denetimi çalışır
 *   (herhangi bir adım hata verirse ROLLBACK: ne reçete ne de kalemlerinden biri kalır)
 * </pre>
 *
 * Demoda ROLLBACK'i göstermenin iki yolu:
 *   1. Aynı ilacı iki satıra seçmek -> PrescriptionItem birincil anahtar ihlali (23505).
 *      Reçete satırı daha önce eklenmiş olsa da geri alınır.
 *   2. Hiç ilaç seçmeden kaydetmek -> COMMIT anında trg_prescription_not_empty hata verir.
 * Bu iki durum bilerek Java'da önceden denetlenmiyor: kuralı veritabanı uygular.
 */
@Controller
public class DoctorPrescriptionController {

    private final Tx tx;

    public DoctorPrescriptionController(Tx tx) {
        this.tx = tx;
    }

    @GetMapping("/doctor/prescriptions/new")
    public String form(@RequestParam(required = false) Integer visitId, HttpSession session, Model model,
                       RedirectAttributes flash) throws SQLException {
        int doctorId = DoctorVisitController.me(session);
        if (visitId == null) {
            // Önce muayene seçilir: doktorun son muayeneleri (idx_visit_doctor_date)
            model.addAttribute("visits", tx.read(conn -> Rows.list(conn, """
                SELECT visit_id, visit_date, patient_name, diagnoses, prescription_count
                  FROM v_visit_history
                 WHERE doctor_id = ?
                 ORDER BY visit_date DESC
                 LIMIT 15
                """, doctorId)));
            return "doctor/prescription_pick";
        }
        Map<String, Object> visit = tx.read(conn -> Rows.one(conn,
            "SELECT * FROM v_visit_history WHERE visit_id = ? AND doctor_id = ?", visitId, doctorId));
        if (visit == null) {
            flash.addFlashAttribute("error", "Muayene bulunamadı.");
            return "redirect:/doctor/prescriptions/new";
        }
        model.addAttribute("visit", visit);
        model.addAttribute("diagnoses", tx.read(conn -> VisitQueries.diagnoses(conn, visitId)));
        model.addAttribute("medicines", tx.read(conn -> Rows.list(conn,
            "SELECT medicine_id, name, active_ingredient FROM Medicine ORDER BY name")));
        model.addAttribute("rows", 5);
        return "doctor/prescription_new";
    }

    @PostMapping("/doctor/prescriptions")
    public String create(@RequestParam int visitId,
                         @RequestParam(name = "medicineId", required = false) List<String> medicineIds,
                         @RequestParam(name = "dose", required = false) List<String> doses,
                         @RequestParam(name = "frequency", required = false) List<String> frequencies,
                         @RequestParam(name = "durationDays", required = false) List<String> durations,
                         HttpSession session, RedirectAttributes flash) {
        int doctorId = DoctorVisitController.me(session);
        try {
            String no = tx.run("Reçete yazma (TX3)", conn -> {
                // 1) Muayene bu doktorun mu? FOR SHARE: transaction bitene kadar muayene silinemez.
                Map<String, Object> v = Rows.one(conn,
                    "SELECT doctor_id FROM Visit WHERE visit_id = ? FOR SHARE", visitId);
                if (v == null || (int) v.get("doctor_id") != doctorId) {
                    throw new UserException("Muayene bulunamadı.");
                }

                // 2) Reçete. Numara id'den üretilir: ER<yıl>-<7 hane>. UNIQUE kısıtı çakışmayı engeller.
                int prescriptionId;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT nextval(pg_get_serial_sequence('prescription', 'prescription_id'))");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    prescriptionId = rs.getInt(1);
                }
                String prescriptionNo = String.format("ER%d-%07d", LocalDateTime.now().getYear(), prescriptionId);
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO Prescription (prescription_id, visit_id, issued_at, prescription_no)
                        VALUES (?, ?, LOCALTIMESTAMP(0), ?)
                        """)) {
                    ps.setInt(1, prescriptionId);
                    ps.setInt(2, visitId);
                    ps.setString(3, prescriptionNo);
                    ps.executeUpdate();
                }

                // 3) İlaç kalemleri, tek seferde (executeBatch). İlaç seçilmemiş satırlar atlanır.
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO PrescriptionItem (prescription_id, medicine_id, dose, frequency, duration_days)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
                    int n = medicineIds == null ? 0 : medicineIds.size();
                    for (int i = 0; i < n; i++) {
                        String mid = medicineIds.get(i);
                        if (mid == null || mid.isBlank()) continue;
                        ps.setInt(1, prescriptionId);
                        ps.setInt(2, parseInt(mid, "ilaç"));
                        ps.setString(3, DoctorVisitController.blankToNull(get(doses, i)));
                        ps.setString(4, DoctorVisitController.blankToNull(get(frequencies, i)));
                        String d = get(durations, i);
                        if (d == null || d.isBlank()) {
                            ps.setNull(5, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(5, parseInt(d, "kullanım süresi"));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return prescriptionNo;
            });
            flash.addFlashAttribute("success", "Reçete " + no + " kaydedildi (COMMIT).");
            return "redirect:/doctor/visits/" + visitId;
        } catch (Exception e) {
            flash.addFlashAttribute("error", DoctorVisitController.sentence(explain(e)) + " Reçetenin tamamı geri alındı (ROLLBACK).");
            return "redirect:/doctor/prescriptions/new?visitId=" + visitId;
        }
    }

    /** Reçeteye özgü hataları anlaşılır hâle getirir; gerisini SqlErrors'a bırakır. */
    private static String explain(Exception e) {
        SQLException sql = findSql(e);
        if (sql != null && "23505".equals(sql.getSQLState())
                && String.valueOf(sql.getMessage()).contains("prescriptionitem_pkey")) {
            return "Aynı ilaç bir reçeteye iki kez eklenemez (PrescriptionItem birincil anahtarı).";
        }
        return SqlErrors.message(sql != null ? sql : e);
    }

    /** executeBatch hatası BatchUpdateException olarak gelir; asıl sebep getNextException'dadır. */
    private static SQLException findSql(Throwable e) {
        if (!(e instanceof SQLException s)) return null;
        return s.getNextException() != null ? s.getNextException() : s;
    }

    private static String get(List<String> list, int i) {
        return list != null && i < list.size() ? list.get(i) : null;
    }

    private static int parseInt(String s, String field) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new UserException("Geçersiz " + field + " değeri: " + s);
        }
    }
}
