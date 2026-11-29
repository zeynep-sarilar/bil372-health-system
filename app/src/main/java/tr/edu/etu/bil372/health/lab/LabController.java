package tr.edu.etu.bil372.health.lab;

import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tr.edu.etu.bil372.health.common.CurrentUser;
import tr.edu.etu.bil372.health.common.Rows;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Tahlil modülü.
 *   Hasta:  Tahlil Sonuçlarım  (/patient/labs)  — sonuçlar, referans aralığı, aralık dışı işareti
 *   Doktor: Tahlil             (/doctor/labs)   — kendi muayenelerine sonuç girme ve görüntüleme
 *
 * Okumalar v_lab_result_detail view'ından yapılır (03_views.sql). "Kendi kaydı" kısıtı her
 * sorguda PreparedStatement parametresiyle konur (WHERE patient_id = ? / doctor_id = ?).
 */
@Controller
public class LabController {

    private final Tx tx;

    public LabController(Tx tx) {
        this.tx = tx;
    }

    private static CurrentUser user(HttpSession session) {
        return (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
    }

    // ------------------------------------------------------------------
    // Hasta: Tahlil Sonuçlarım
    // ------------------------------------------------------------------
    @GetMapping("/patient/labs")
    public String patientLabs(@RequestParam(required = false) Integer test,
                              @RequestParam(defaultValue = "false") boolean outOnly,
                              HttpSession session, Model model) throws SQLException {
        int me = user(session).personId();
        tx.read(conn -> {
            // Filtreler isteğe bağlı: "? IS NULL OR ..." kalıbı tek bir sabit SQL metniyle
            // hem filtreli hem filtresiz çalışır (kullanıcı girdisi SQL'e eklenmez).
            String sql = """
                SELECT result_id, result_date, test_name, result_value, unit, ref_min, ref_max,
                       result_flag, doctor_title, doctor_first_name, doctor_last_name,
                       institution_name
                  FROM v_lab_result_detail
                 WHERE patient_id = ?
                   AND (CAST(? AS INT) IS NULL OR test_id = ?)
                   AND (NOT ? OR result_flag <> 'NORMAL')
                 ORDER BY result_date DESC, test_name
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, me);
                if (test == null) {
                    ps.setNull(2, Types.INTEGER);
                    ps.setNull(3, Types.INTEGER);
                } else {
                    ps.setInt(2, test);
                    ps.setInt(3, test);
                }
                ps.setBoolean(4, outOnly);
                model.addAttribute("results", Rows.list(ps, 500));
            }
            // Filtre listesi: yalnızca hastanın sonucu olan tahliller + özet sayılar
            String testsSql = """
                SELECT test_id, test_name,
                       COUNT(*)                                    AS total,
                       COUNT(*) FILTER (WHERE result_flag <> 'NORMAL') AS out_of_range
                  FROM v_lab_result_detail
                 WHERE patient_id = ?
                 GROUP BY test_id, test_name
                 ORDER BY test_name
                """;
            try (PreparedStatement ps = conn.prepareStatement(testsSql)) {
                ps.setInt(1, me);
                model.addAttribute("tests", Rows.list(ps));
            }
            return null;
        });
        model.addAttribute("selectedTest", test);
        model.addAttribute("outOnly", outOnly);
        return "patient/labs";
    }

    // ------------------------------------------------------------------
    // Doktor: Tahlil
    // ------------------------------------------------------------------
    @GetMapping("/doctor/labs")
    public String doctorLabs(@RequestParam(required = false) Integer visit,
                             HttpSession session, Model model) throws SQLException {
        int me = user(session).personId();
        tx.read(conn -> {
            // Doktorun son muayeneleri (sonuç girilecek muayeneyi seçmek için)
            String visitsSql = """
                SELECT v.visit_id, v.visit_date, p.first_name, p.last_name,
                       (SELECT COUNT(*) FROM LabResult r WHERE r.visit_id = v.visit_id) AS result_count
                  FROM Visit v
                  JOIN Person p ON p.person_id = v.patient_id
                 WHERE v.doctor_id = ?
                   AND v.visit_date <= LOCALTIMESTAMP
                 ORDER BY v.visit_date DESC
                 LIMIT 30
                """;
            try (PreparedStatement ps = conn.prepareStatement(visitsSql)) {
                ps.setInt(1, me);
                model.addAttribute("visits", Rows.list(ps));
            }
            if (visit != null) {
                String oneVisit = """
                    SELECT v.visit_id, v.visit_date, p.first_name, p.last_name
                      FROM Visit v JOIN Person p ON p.person_id = v.patient_id
                     WHERE v.visit_id = ? AND v.doctor_id = ?
                    """;
                try (PreparedStatement ps = conn.prepareStatement(oneVisit)) {
                    ps.setInt(1, visit);
                    ps.setInt(2, me);
                    Map<String, Object> v = Rows.one(ps);
                    if (v == null) {
                        model.addAttribute("error", "Bu muayene size ait değil ya da bulunamadı.");
                    } else {
                        model.addAttribute("selectedVisit", v);
                        String resSql = """
                            SELECT result_date, test_name, result_value, unit, ref_min, ref_max, result_flag
                              FROM v_lab_result_detail
                             WHERE visit_id = ?
                             ORDER BY result_date DESC, test_name
                            """;
                        try (PreparedStatement ps2 = conn.prepareStatement(resSql)) {
                            ps2.setInt(1, visit);
                            model.addAttribute("visitResults", Rows.list(ps2));
                        }
                    }
                }
            }
            String recentSql = """
                SELECT result_date, visit_id, patient_first_name, patient_last_name, test_name,
                       result_value, unit, ref_min, ref_max, result_flag
                  FROM v_lab_result_detail
                 WHERE doctor_id = ?
                 ORDER BY result_date DESC
                 LIMIT 50
                """;
            try (PreparedStatement ps = conn.prepareStatement(recentSql)) {
                ps.setInt(1, me);
                model.addAttribute("recent", Rows.list(ps));
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT test_id, name, unit, ref_min, ref_max FROM LabTest ORDER BY name")) {
                model.addAttribute("labTests", Rows.list(ps));
            }
            return null;
        });
        return "doctor/labs";
    }

    @PostMapping("/doctor/labs")
    public String addResult(@RequestParam int visitId, @RequestParam int testId,
                            @RequestParam String value, HttpSession session,
                            RedirectAttributes flash) {
        int me = user(session).personId();
        try {
            String flag = tx.run("Tahlil sonucu girme", conn -> {
                BigDecimal v = parseValue(value);
                // Muayene bu doktora mı ait? (Başka doktorun muayenesine sonuç girilemez.)
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT 1 FROM Visit WHERE visit_id = ? AND doctor_id = ?")) {
                    ps.setInt(1, visitId);
                    ps.setInt(2, me);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new UserException("Bu muayene size ait değil.");
                    }
                }
                // Sonucu ekle ve referans aralığına göre durumunu aynı sorguda hesapla
                String sql = """
                    INSERT INTO LabResult (visit_id, test_id, result_value, result_date)
                    VALUES (?, ?, ?, LOCALTIMESTAMP)
                    RETURNING (SELECT CASE WHEN ? < t.ref_min THEN 'DUSUK'
                                           WHEN ? > t.ref_max THEN 'YUKSEK'
                                           ELSE 'NORMAL' END
                                 FROM LabTest t WHERE t.test_id = ?)
                    """;
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, visitId);
                    ps.setInt(2, testId);
                    ps.setBigDecimal(3, v);
                    ps.setBigDecimal(4, v);
                    ps.setBigDecimal(5, v);
                    ps.setInt(6, testId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getString(1);
                    }
                }
            });
            flash.addFlashAttribute("success", switch (flag) {
                case "DUSUK" -> "Sonuç kaydedildi. Dikkat: referans aralığının ALTINDA.";
                case "YUKSEK" -> "Sonuç kaydedildi. Dikkat: referans aralığının ÜSTÜNDE.";
                default -> "Sonuç kaydedildi (referans aralığında).";
            });
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/doctor/labs?visit=" + visitId;
    }

    private static BigDecimal parseValue(String raw) {
        try {
            BigDecimal v = new BigDecimal(raw.trim().replace(',', '.'));
            if (v.signum() < 0) throw new UserException("Sonuç değeri negatif olamaz.");
            if (v.precision() - v.scale() > 8) throw new UserException("Sonuç değeri çok büyük.");
            return v;
        } catch (NumberFormatException e) {
            throw new UserException("Sonuç değeri sayı olmalı (ör. 13,5).");
        }
    }
}
