package tr.edu.etu.bil372.health.visit;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Muayene ve reçete ekranlarının ortak okuma sorguları (hasta ve doktor sayfaları kullanır). */
final class VisitQueries {

    private VisitQueries() {}

    /** Muayenenin tanıları. */
    static List<Map<String, Object>> diagnoses(Connection conn, int visitId) throws SQLException {
        return Rows.list(conn, """
            SELECT dg.diagnosis_id, dg.icd_code, ic.name, dg.note
              FROM Diagnosis dg
              JOIN IcdCode ic ON ic.icd_code = dg.icd_code
             WHERE dg.visit_id = ?
             ORDER BY dg.diagnosis_id
            """, visitId);
    }

    /**
     * v_prescription_detail'den gelen ilaç satırlarını reçetelere gruplar:
     * [{prescription_id, prescription_no, issued_at, doctor_name, ..., items: [...]}]
     */
    static List<Map<String, Object>> groupPrescriptions(List<Map<String, Object>> itemRows) {
        Map<Object, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> r : itemRows) {
            Map<String, Object> p = byId.computeIfAbsent(r.get("prescription_id"), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                for (String col : new String[]{"prescription_id", "prescription_no", "issued_at",
                        "visit_id", "visit_date", "doctor_name"}) {
                    m.put(col, r.get(col));
                }
                m.put("items", new ArrayList<Map<String, Object>>());
                m.put("is_active", false);
                return m;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) p.get("items");
            items.add(r);
            if (Boolean.TRUE.equals(r.get("is_active"))) {
                p.put("is_active", true);   // en az bir ilacın kullanım süresi sürüyor
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** Bir muayenenin reçeteleri (ilaçlarıyla). */
    static List<Map<String, Object>> prescriptionsOfVisit(Connection conn, int visitId) throws SQLException {
        return groupPrescriptions(Rows.list(conn, """
            SELECT * FROM v_prescription_detail
             WHERE visit_id = ?
             ORDER BY issued_at, prescription_id, medicine_name
            """, visitId));
    }
}
