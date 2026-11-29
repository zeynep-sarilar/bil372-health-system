package tr.edu.etu.bil372.health.admin;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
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
 * Yönetici: Kurum ve Poliklinik Yönetimi (/admin/institutions). Sahibi: İpek.
 * Ara rapor Bölüm 8: kurum ve poliklinik ekleme, düzenleme, silme (Institution, Department,
 * InstitutionDepartment).
 *
 * Silme kuralları veritabanındadır (00_schema.sql): Doctor (institution_id, department_id)
 * -> InstitutionDepartment ve Visit.institution_id RESTRICT/NO ACTION. Yani doktoru ya da
 * muayene kaydı olan kurum/poliklinik silinemez. Uygulama önce sayarak anlaşılır bir mesaj
 * verir; asıl güvence yine yabancı anahtardır (sayım ile silme arasında yeni bir kayıt
 * eklenirse FK hatası -> ROLLBACK).
 */
@Controller
public class InstitutionController {

    static final List<String> TYPES = List.of("HASTANE", "ASM");

    private final Tx tx;

    public InstitutionController(Tx tx) {
        this.tx = tx;
    }

    // ------------------------------------------------------------------
    // Liste
    // ------------------------------------------------------------------
    @GetMapping("/admin/institutions")
    public String list(Model model) throws SQLException {
        tx.read(conn -> {
            String instSql = """
                SELECT i.institution_id, i.name, i.type, i.city, i.district,
                       (SELECT COUNT(*) FROM InstitutionDepartment x
                         WHERE x.institution_id = i.institution_id) AS department_count,
                       (SELECT COUNT(*) FROM Doctor d
                         WHERE d.institution_id = i.institution_id)  AS doctor_count
                  FROM Institution i
                 ORDER BY i.city, i.name
                """;
            try (PreparedStatement ps = conn.prepareStatement(instSql)) {
                model.addAttribute("institutions", Rows.list(ps));
            }
            String depSql = """
                SELECT dep.department_id, dep.name,
                       (SELECT COUNT(*) FROM InstitutionDepartment x
                         WHERE x.department_id = dep.department_id) AS institution_count,
                       (SELECT COUNT(*) FROM Doctor d
                         WHERE d.department_id = dep.department_id)  AS doctor_count
                  FROM Department dep
                 ORDER BY dep.name
                """;
            try (PreparedStatement ps = conn.prepareStatement(depSql)) {
                model.addAttribute("departments", Rows.list(ps));
            }
            return null;
        });
        model.addAttribute("types", TYPES);
        return "admin/institutions";
    }

    // ------------------------------------------------------------------
    // Kurum: ekle / düzenle / sil
    // ------------------------------------------------------------------
    @PostMapping("/admin/institutions")
    public String create(@RequestParam String name, @RequestParam String type,
                         @RequestParam String city, @RequestParam(required = false) String district,
                         RedirectAttributes flash) {
        try {
            int id = tx.run("Kurum ekleme", conn -> {
                validateInstitution(name, type, city);
                String sql = """
                    INSERT INTO Institution (name, type, city, district)
                    VALUES (?, ?, ?, ?) RETURNING institution_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, name.trim());
                    ps.setString(2, type);
                    ps.setString(3, city.trim());
                    ps.setString(4, blankToNull(district));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getInt(1);
                    }
                }
            });
            flash.addFlashAttribute("success", "Kurum eklendi. Şimdi polikliniklerini seçebilirsiniz.");
            return "redirect:/admin/institutions/" + id;
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
            return "redirect:/admin/institutions";
        }
    }

    @GetMapping("/admin/institutions/{id}")
    public String edit(@PathVariable int id, Model model, RedirectAttributes flash) throws SQLException {
        Map<String, Object> inst = tx.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT institution_id, name, type, city, district FROM Institution WHERE institution_id = ?")) {
                ps.setInt(1, id);
                return Rows.one(ps);
            }
        });
        if (inst == null) {
            flash.addFlashAttribute("error", "Kurum bulunamadı.");
            return "redirect:/admin/institutions";
        }
        tx.read(conn -> {
            // Tüm poliklinikler; bu kurumda açık mı ve kaç doktor çalışıyor
            String sql = """
                SELECT dep.department_id, dep.name,
                       EXISTS (SELECT 1 FROM InstitutionDepartment x
                                WHERE x.institution_id = ? AND x.department_id = dep.department_id) AS linked,
                       (SELECT COUNT(*) FROM Doctor d
                         WHERE d.institution_id = ? AND d.department_id = dep.department_id)  AS doctor_count
                  FROM Department dep
                 ORDER BY dep.name
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, id);
                ps.setInt(2, id);
                model.addAttribute("departments", Rows.list(ps));
            }
            return null;
        });
        model.addAttribute("inst", inst);
        model.addAttribute("types", TYPES);
        return "admin/institution_edit";
    }

    @PostMapping("/admin/institutions/{id}")
    public String update(@PathVariable int id, @RequestParam String name, @RequestParam String type,
                         @RequestParam String city, @RequestParam(required = false) String district,
                         RedirectAttributes flash) {
        try {
            tx.run("Kurum güncelleme", conn -> {
                validateInstitution(name, type, city);
                String sql = "UPDATE Institution SET name = ?, type = ?, city = ?, district = ? WHERE institution_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, name.trim());
                    ps.setString(2, type);
                    ps.setString(3, city.trim());
                    ps.setString(4, blankToNull(district));
                    ps.setInt(5, id);
                    if (ps.executeUpdate() == 0) throw new UserException("Kurum bulunamadı.");
                }
                return null;
            });
            flash.addFlashAttribute("success", "Kurum bilgileri güncellendi.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/institutions/" + id;
    }

    /**
     * Kurum silme: önce kurumun poliklinik eşleşmeleri, sonra kurum silinir. İki DELETE tek
     * transaction'dadır; kurumun muayene kaydı varsa ikinci DELETE FK hatası verir ve
     * ROLLBACK ile ilk DELETE de geri alınır (kurum yarım silinmiş kalmaz).
     */
    @PostMapping("/admin/institutions/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes flash) {
        try {
            String name = tx.run("Kurum silme", conn -> {
                String instName;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT name FROM Institution WHERE institution_id = ? FOR UPDATE")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new UserException("Kurum bulunamadı.");
                        instName = rs.getString(1);
                    }
                }
                long doctors = count(conn, "SELECT COUNT(*) FROM Doctor WHERE institution_id = ?", id);
                if (doctors > 0) {
                    throw new UserException(instName + " kurumunda " + doctors
                            + " doktor çalışıyor; önce doktorları başka kuruma taşıyın.");
                }
                long visits = count(conn, "SELECT COUNT(*) FROM Visit WHERE institution_id = ?", id);
                if (visits > 0) {
                    throw new UserException(instName + " kurumunda " + visits
                            + " muayene kaydı var; tıbbi kayıtları olan kurum silinemez.");
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM InstitutionDepartment WHERE institution_id = ?")) {
                    ps.setInt(1, id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM Institution WHERE institution_id = ?")) {
                    ps.setInt(1, id);
                    ps.executeUpdate();
                }
                return instName;
            });
            flash.addFlashAttribute("success", name + " silindi.");
            return "redirect:/admin/institutions";
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
            return "redirect:/admin/institutions/" + id;
        }
    }

    /** Kuruma poliklinik ekleme / kurumdan poliklinik kaldırma (InstitutionDepartment). */
    @PostMapping("/admin/institutions/{id}/departments")
    public String toggleDepartment(@PathVariable int id, @RequestParam int departmentId,
                                   @RequestParam String action, RedirectAttributes flash) {
        try {
            String msg = tx.run("Kurum-poliklinik eşleşmesi", conn -> {
                if ("add".equals(action)) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO InstitutionDepartment (institution_id, department_id) VALUES (?, ?)")) {
                        ps.setInt(1, id);
                        ps.setInt(2, departmentId);
                        ps.executeUpdate();
                    }
                    return "Poliklinik kuruma eklendi.";
                }
                if ("remove".equals(action)) {
                    long doctors = count(conn,
                            "SELECT COUNT(*) FROM Doctor WHERE institution_id = ? AND department_id = ?",
                            id, departmentId);
                    if (doctors > 0) {
                        throw new UserException("Bu poliklinikte " + doctors
                                + " doktor çalışıyor; önce doktorları başka polikliniğe taşıyın.");
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "DELETE FROM InstitutionDepartment WHERE institution_id = ? AND department_id = ?")) {
                        ps.setInt(1, id);
                        ps.setInt(2, departmentId);
                        if (ps.executeUpdate() == 0) throw new UserException("Bu poliklinik kurumda zaten yok.");
                    }
                    return "Poliklinik kurumdan kaldırıldı.";
                }
                throw new UserException("Geçersiz işlem.");
            });
            flash.addFlashAttribute("success", msg);
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/institutions/" + id;
    }

    // ------------------------------------------------------------------
    // Poliklinik (Department): ekle / yeniden adlandır / sil
    // ------------------------------------------------------------------
    @PostMapping("/admin/departments")
    public String createDepartment(@RequestParam String name, RedirectAttributes flash) {
        try {
            tx.run("Poliklinik ekleme", conn -> {
                String n = requireText(name, "Poliklinik adı");
                if (count(conn, "SELECT COUNT(*) FROM Department WHERE lower(name) = lower(?)", n) > 0) {
                    throw new UserException("Bu adda bir poliklinik zaten var.");
                }
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO Department (name) VALUES (?)")) {
                    ps.setString(1, n);
                    ps.executeUpdate();
                }
                return null;
            });
            flash.addFlashAttribute("success", "Poliklinik eklendi. Kurum sayfasından kurumlara bağlayabilirsiniz.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/institutions";
    }

    @PostMapping("/admin/departments/{id}")
    public String renameDepartment(@PathVariable int id, @RequestParam String name, RedirectAttributes flash) {
        try {
            tx.run("Poliklinik güncelleme", conn -> {
                String n = requireText(name, "Poliklinik adı");
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE Department SET name = ? WHERE department_id = ?")) {
                    ps.setString(1, n);
                    ps.setInt(2, id);
                    if (ps.executeUpdate() == 0) throw new UserException("Poliklinik bulunamadı.");
                }
                return null;
            });
            flash.addFlashAttribute("success", "Poliklinik adı güncellendi.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/institutions";
    }

    @PostMapping("/admin/departments/{id}/delete")
    public String deleteDepartment(@PathVariable int id, RedirectAttributes flash) {
        try {
            tx.run("Poliklinik silme", conn -> {
                long links = count(conn, "SELECT COUNT(*) FROM InstitutionDepartment WHERE department_id = ?", id);
                if (links > 0) {
                    throw new UserException("Poliklinik " + links
                            + " kurumda açık; önce kurumlardan kaldırın.");
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM Department WHERE department_id = ?")) {
                    ps.setInt(1, id);
                    if (ps.executeUpdate() == 0) throw new UserException("Poliklinik bulunamadı.");
                }
                return null;
            });
            flash.addFlashAttribute("success", "Poliklinik silindi.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/institutions";
    }

    // ------------------------------------------------------------------
    private static void validateInstitution(String name, String type, String city) {
        requireText(name, "Kurum adı");
        requireText(city, "İl");
        if (!TYPES.contains(type)) throw new UserException("Geçersiz kurum türü.");
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) throw new UserException(label + " boş olamaz.");
        return value.trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static long count(java.sql.Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
