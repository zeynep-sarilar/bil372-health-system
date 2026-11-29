package tr.edu.etu.bil372.health.share;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
 * Veri paylaşım izni modülü.
 *   Hasta:  Paylaşım İzinleri (/patient/shares)  — izin verme (TX4), izni geri alma
 *   Doktor: Hasta Kayıtları   (/doctor/patients) — geçerli izin veren hastaların kayıtları
 *
 * İzin kapsamları (DataShare.scope): TUMU, MUAYENE (muayene + tanı), RECETE, TAHLIL.
 * Geri alınan izin silinmez; expires_at geri alma anına çekilir (geçmiş korunur).
 */
@Controller
public class ShareController {

    /** Kapsam -> ekranda görünen ad. Sıra formdaki sıradır. */
    static final Map<String, String> SCOPES = new java.util.LinkedHashMap<>();
    static {
        SCOPES.put("TUMU", "Tüm kayıtlar");
        SCOPES.put("MUAYENE", "Muayene ve tanılar");
        SCOPES.put("RECETE", "Reçeteler");
        SCOPES.put("TAHLIL", "Tahlil sonuçları");
    }
    /** İzin süresi seçenekleri (gün). */
    static final List<Integer> DURATIONS = List.of(7, 30, 90, 180, 365);
    static final int MAX_DAYS = 365;

    private final Tx tx;

    public ShareController(Tx tx) {
        this.tx = tx;
    }

    private static CurrentUser user(HttpSession session) {
        return (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
    }

    // ------------------------------------------------------------------
    // Hasta: Paylaşım İzinleri
    // ------------------------------------------------------------------
    @GetMapping("/patient/shares")
    public String patientShares(HttpSession session, Model model) throws SQLException {
        int me = user(session).personId();
        tx.read(conn -> {
            String sharesSql = """
                SELECT share_id, doctor_title, doctor_first_name, doctor_last_name,
                       department_name, institution_name, scope, granted_at, expires_at, is_active
                  FROM v_data_share_detail
                 WHERE patient_id = ?
                 ORDER BY is_active DESC, granted_at DESC
                """;
            try (PreparedStatement ps = conn.prepareStatement(sharesSql)) {
                ps.setInt(1, me);
                model.addAttribute("shares", Rows.list(ps));
            }
            // Doktor listesi: poliklinik, ad sırasıyla (formda poliklinik başlıkları altında)
            String doctorsSql = """
                SELECT d.person_id, d.title, p.first_name, p.last_name,
                       dep.name AS department_name, i.name AS institution_name, i.city
                  FROM Doctor d
                  JOIN Person p       ON p.person_id       = d.person_id
                  JOIN Department dep ON dep.department_id = d.department_id
                  JOIN Institution i  ON i.institution_id  = d.institution_id
                 ORDER BY dep.name, p.last_name, p.first_name
                """;
            try (PreparedStatement ps = conn.prepareStatement(doctorsSql)) {
                model.addAttribute("doctorsByDepartment", groupBy(Rows.list(ps), "department_name"));
            }
            return null;
        });
        model.addAttribute("scopes", SCOPES);
        model.addAttribute("durations", DURATIONS);
        return "patient/shares";
    }

    /**
     * TX4 — İzin verme (ara rapor Bölüm 5, senaryo 4).
     * Doktor, kapsam ve süre doğrulanır; DataShare eklenir. Herhangi bir adım başarısız olursa
     * ROLLBACK: yarım kalmış bir izin oluşmaz.
     *
     *   BEGIN
     *   1. Hastanın Patient satırı kilitlenir (FOR UPDATE). Aynı hastanın eşzamanlı iki izin
     *      işlemi sıraya girer; ikisi birden "aktif izin yok" görüp aynı izni iki kez ekleyemez.
     *      (Var olmayan bir DataShare satırı kilitlenemeyeceği için kilit hasta satırına konur.)
     *   2. Doktor var mı? (FOR SHARE: işlem bitene kadar doktor kaydı silinemez/değişemez)
     *   3. Kapsam ve süre geçerli mi?
     *   4. Bu doktora bu kapsamı zaten kapsayan (aynı kapsam ya da TUMU) geçerli bir izin var mı?
     *   5. INSERT INTO DataShare
     *   COMMIT  (hata -> ROLLBACK)
     */
    @PostMapping("/patient/shares")
    public String grant(@RequestParam int doctorId, @RequestParam String scope,
                        @RequestParam int days, HttpSession session, RedirectAttributes flash) {
        int me = user(session).personId();
        try {
            String doctorName = tx.run("İzin verme (TX4)", conn -> {
                // 1. Hasta satırını kilitle
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT person_id FROM Patient WHERE person_id = ? FOR UPDATE")) {
                    ps.setInt(1, me);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new UserException("Hasta kaydı bulunamadı.");
                    }
                }
                // 2. Doktoru doğrula
                String name;
                String doctorSql = """
                    SELECT concat_ws(' ', d.title, p.first_name, p.last_name)
                      FROM Doctor d JOIN Person p ON p.person_id = d.person_id
                     WHERE d.person_id = ?
                       FOR SHARE OF d
                    """;
                try (PreparedStatement ps = conn.prepareStatement(doctorSql)) {
                    ps.setInt(1, doctorId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new UserException("Seçilen doktor bulunamadı.");
                        name = rs.getString(1);
                    }
                }
                // 3. Kapsam ve süre (veritabanında da CHECK var; burada kullanıcıya anlaşılır mesaj)
                if (!SCOPES.containsKey(scope)) {
                    throw new UserException("Geçersiz izin kapsamı: " + scope);
                }
                if (days < 1 || days > MAX_DAYS) {
                    throw new UserException("İzin süresi 1 ile " + MAX_DAYS + " gün arasında olmalı.");
                }
                // 4. Kapsayan geçerli izin var mı?
                String existingSql = """
                    SELECT scope, expires_at
                      FROM DataShare
                     WHERE patient_id = ? AND doctor_id = ?
                       AND granted_at <= LOCALTIMESTAMP AND expires_at > LOCALTIMESTAMP
                       AND (scope = ? OR scope = 'TUMU')
                    """;
                try (PreparedStatement ps = conn.prepareStatement(existingSql)) {
                    ps.setInt(1, me);
                    ps.setInt(2, doctorId);
                    ps.setString(3, scope);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new UserException("Bu doktora bu kayıtları kapsayan geçerli bir izniniz zaten var ("
                                    + SCOPES.get(rs.getString("scope")) + ", bitiş: "
                                    + rs.getTimestamp("expires_at").toLocalDateTime().toLocalDate() + ").");
                        }
                    }
                }
                // 5. İzni ekle
                String insertSql = """
                    INSERT INTO DataShare (patient_id, doctor_id, scope, granted_at, expires_at)
                    VALUES (?, ?, ?, LOCALTIMESTAMP, LOCALTIMESTAMP + make_interval(days => ?))
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    ps.setInt(1, me);
                    ps.setInt(2, doctorId);
                    ps.setString(3, scope);
                    ps.setInt(4, days);
                    ps.executeUpdate();
                }
                return name;
            });
            flash.addFlashAttribute("success", doctorName + " için " + days + " günlük izin verildi ("
                    + SCOPES.get(scope) + ").");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/patient/shares";
    }

    /** İzni geri alma: satır silinmez, expires_at şimdiye çekilir. Yalnızca kendi, geçerli izni. */
    @PostMapping("/patient/shares/{shareId}/revoke")
    public String revoke(@PathVariable int shareId, HttpSession session, RedirectAttributes flash) {
        int me = user(session).personId();
        try {
            tx.run("İzin geri alma", conn -> {
                String sql = """
                    UPDATE DataShare
                       SET expires_at = LOCALTIMESTAMP
                     WHERE share_id = ? AND patient_id = ?
                       AND granted_at < LOCALTIMESTAMP AND expires_at > LOCALTIMESTAMP
                    """;
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, shareId);
                    ps.setInt(2, me);
                    if (ps.executeUpdate() == 0) {
                        throw new UserException("İzin bulunamadı ya da zaten sona ermiş.");
                    }
                }
                return null;
            });
            flash.addFlashAttribute("success", "İzin geri alındı. Doktor artık bu kayıtları göremez.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/patient/shares";
    }

    // ------------------------------------------------------------------
    // Doktor: Hasta Kayıtları
    // ------------------------------------------------------------------
    @GetMapping("/doctor/patients")
    public String doctorPatients(HttpSession session, Model model) throws SQLException {
        int me = user(session).personId();
        tx.read(conn -> {
            // Geçerli izin veren hastalar; bir hastanın birden fazla kapsamda izni olabilir.
            String sql = """
                SELECT patient_id, patient_first_name, patient_last_name,
                       string_agg(scope, ', ' ORDER BY scope) AS scopes,
                       MIN(granted_at) AS first_granted,
                       MAX(expires_at) AS last_expires
                  FROM v_data_share_detail
                 WHERE doctor_id = ? AND is_active
                 GROUP BY patient_id, patient_first_name, patient_last_name
                 ORDER BY patient_last_name, patient_first_name
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, me);
                model.addAttribute("patients", Rows.list(ps));
            }
            return null;
        });
        model.addAttribute("scopes", SCOPES);
        return "doctor/patients";
    }

    @GetMapping("/doctor/patients/{patientId}")
    public String patientRecords(@PathVariable int patientId, HttpSession session, Model model,
                                 RedirectAttributes flash) throws SQLException {
        int me = user(session).personId();
        Set<String> scopes = tx.read(conn -> {
            String sql = """
                SELECT scope FROM DataShare
                 WHERE doctor_id = ? AND patient_id = ?
                   AND granted_at <= LOCALTIMESTAMP AND expires_at > LOCALTIMESTAMP
                """;
            Set<String> s = new TreeSet<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, me);
                ps.setInt(2, patientId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) s.add(rs.getString(1));
                }
            }
            return s;
        });
        if (scopes.isEmpty()) {
            flash.addFlashAttribute("error", "Bu hastadan geçerli bir paylaşım izniniz yok.");
            return "redirect:/doctor/patients";
        }
        boolean all = scopes.contains("TUMU");
        boolean canVisits = all || scopes.contains("MUAYENE");
        boolean canPrescriptions = all || scopes.contains("RECETE");
        boolean canLabs = all || scopes.contains("TAHLIL");

        tx.read(conn -> {
            String patientSql = """
                SELECT p.person_id, p.first_name, p.last_name, p.birth_date, p.gender, pt.blood_type
                  FROM Patient pt JOIN Person p ON p.person_id = pt.person_id
                 WHERE pt.person_id = ?
                """;
            try (PreparedStatement ps = conn.prepareStatement(patientSql)) {
                ps.setInt(1, patientId);
                model.addAttribute("patient", Rows.one(ps));
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT scope, granted_at, expires_at FROM v_data_share_detail
                     WHERE doctor_id = ? AND patient_id = ? AND is_active
                     ORDER BY scope
                    """)) {
                ps.setInt(1, me);
                ps.setInt(2, patientId);
                model.addAttribute("activeShares", Rows.list(ps));
            }
            if (canVisits) {
                String visitsSql = """
                    SELECT v.visit_id, v.visit_date, i.name AS institution_name,
                           dep.name AS department_name,
                           concat_ws(' ', d.title, dp.first_name, dp.last_name) AS doctor,
                           v.complaint,
                           (SELECT string_agg(dg.icd_code || ' ' || ic.name, '; '
                                              ORDER BY dg.diagnosis_id)
                              FROM Diagnosis dg JOIN IcdCode ic ON ic.icd_code = dg.icd_code
                             WHERE dg.visit_id = v.visit_id) AS diagnoses
                      FROM Visit v
                      JOIN Institution i  ON i.institution_id  = v.institution_id
                      JOIN Doctor d       ON d.person_id       = v.doctor_id
                      JOIN Person dp      ON dp.person_id      = d.person_id
                      JOIN Department dep ON dep.department_id = d.department_id
                     WHERE v.patient_id = ?
                     ORDER BY v.visit_date DESC
                     LIMIT 100
                    """;
                try (PreparedStatement ps = conn.prepareStatement(visitsSql)) {
                    ps.setInt(1, patientId);
                    model.addAttribute("visits", Rows.list(ps));
                }
            }
            if (canPrescriptions) {
                String rxSql = """
                    SELECT pr.prescription_no, pr.issued_at,
                           concat_ws(' ', d.title, dp.first_name, dp.last_name) AS doctor,
                           string_agg(m.name || coalesce(' — ' || pi.dose, '')
                                             || coalesce(', ' || pi.frequency, '')
                                             || coalesce(', ' || pi.duration_days || ' gün', ''),
                                      '; ' ORDER BY m.name) AS items
                      FROM Prescription pr
                      JOIN Visit v   ON v.visit_id   = pr.visit_id
                      JOIN Doctor d  ON d.person_id  = v.doctor_id
                      JOIN Person dp ON dp.person_id = d.person_id
                      LEFT JOIN PrescriptionItem pi ON pi.prescription_id = pr.prescription_id
                      LEFT JOIN Medicine m          ON m.medicine_id      = pi.medicine_id
                     WHERE v.patient_id = ?
                     GROUP BY pr.prescription_id, pr.prescription_no, pr.issued_at,
                              d.title, dp.first_name, dp.last_name
                     ORDER BY pr.issued_at DESC
                     LIMIT 100
                    """;
                try (PreparedStatement ps = conn.prepareStatement(rxSql)) {
                    ps.setInt(1, patientId);
                    model.addAttribute("prescriptions", Rows.list(ps));
                }
            }
            if (canLabs) {
                String labsSql = """
                    SELECT result_date, test_name, result_value, unit, ref_min, ref_max, result_flag,
                           institution_name
                      FROM v_lab_result_detail
                     WHERE patient_id = ?
                     ORDER BY result_date DESC, test_name
                     LIMIT 200
                    """;
                try (PreparedStatement ps = conn.prepareStatement(labsSql)) {
                    ps.setInt(1, patientId);
                    model.addAttribute("labs", Rows.list(ps));
                }
            }
            return null;
        });
        model.addAttribute("canVisits", canVisits);
        model.addAttribute("canPrescriptions", canPrescriptions);
        model.addAttribute("canLabs", canLabs);
        model.addAttribute("scopes", SCOPES);
        return "doctor/patient_detail";
    }

    /** Satırları bir sütuna göre sırayı koruyarak gruplar (form için poliklinik başlıkları). */
    private static Map<Object, List<Map<String, Object>>> groupBy(List<Map<String, Object>> rows, String key) {
        Map<Object, List<Map<String, Object>>> groups = new java.util.LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            groups.computeIfAbsent(r.get(key), k -> new java.util.ArrayList<>()).add(r);
        }
        return groups;
    }
}
