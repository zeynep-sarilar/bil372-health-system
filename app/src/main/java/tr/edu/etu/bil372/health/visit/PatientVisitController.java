package tr.edu.etu.bil372.health.visit;

import jakarta.servlet.http.HttpSession;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tr.edu.etu.bil372.health.common.CurrentUser;
import tr.edu.etu.bil372.health.common.Tx;

/**
 * Hasta menüleri: Muayene Geçmişi ve Reçetelerim.
 * Her sorgu oturumdaki hastanın person_id'siyle süzülür: hasta yalnızca kendi kayıtlarını görür.
 * Yalnızca okuma yapılır (transaction gerekmez, tx.read).
 */
@Controller
public class PatientVisitController {

    static final int PAGE_SIZE = 20;

    private final Tx tx;

    public PatientVisitController(Tx tx) {
        this.tx = tx;
    }

    private static int me(HttpSession session) {
        return ((CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY)).personId();
    }

    /** Muayene Geçmişi: v_visit_history, idx_visit_patient_date indeksini kullanır. */
    @GetMapping("/patient/visits")
    public String visits(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model)
            throws SQLException {
        int patientId = me(session);
        int p = Math.max(page, 0);
        Map<String, Object> data = tx.read(conn -> {
            // Bir fazla satır çekilir: varsa "sonraki sayfa" bağlantısı gösterilir.
            List<Map<String, Object>> rows = Rows.list(conn, """
                SELECT visit_id, visit_date, doctor_name, department_name, institution_name,
                       complaint, notes, diagnoses, prescription_count
                  FROM v_visit_history
                 WHERE patient_id = ?
                 ORDER BY visit_date DESC
                 LIMIT ? OFFSET ?
                """, patientId, PAGE_SIZE + 1, p * PAGE_SIZE);
            Map<String, Object> total = Rows.one(conn,
                "SELECT count(*) AS n FROM Visit WHERE patient_id = ?", patientId);
            return Map.of("rows", rows, "total", total.get("n"));
        });
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get("rows");
        model.addAttribute("hasNext", rows.size() > PAGE_SIZE);
        model.addAttribute("visits", rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows);
        model.addAttribute("total", data.get("total"));
        model.addAttribute("page", p);
        return "patient/visits";
    }

    /** Reçetelerim: v_prescription_detail; "aktif" = en az bir ilacın kullanım süresi bitmemiş. */
    @GetMapping("/patient/prescriptions")
    public String prescriptions(@RequestParam(defaultValue = "all") String filter,
                                HttpSession session, Model model) throws SQLException {
        int patientId = me(session);
        boolean activeOnly = "active".equals(filter);
        List<Map<String, Object>> items = tx.read(conn -> Rows.list(conn, """
            SELECT * FROM v_prescription_detail d
             WHERE d.patient_id = ?
               AND (NOT ? OR EXISTS (SELECT 1 FROM v_prescription_detail a
                                      WHERE a.prescription_id = d.prescription_id AND a.is_active))
             ORDER BY issued_at DESC, prescription_id DESC, medicine_name
            """, patientId, activeOnly));
        model.addAttribute("prescriptions", VisitQueries.groupPrescriptions(items));
        model.addAttribute("filter", activeOnly ? "active" : "all");
        return "patient/prescriptions";
    }
}
