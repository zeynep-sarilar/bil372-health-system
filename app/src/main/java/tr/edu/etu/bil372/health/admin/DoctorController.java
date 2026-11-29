package tr.edu.etu.bil372.health.admin;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tr.edu.etu.bil372.health.common.PasswordHasher;
import tr.edu.etu.bil372.health.common.Rows;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;
import tr.edu.etu.bil372.health.common.UserException;

/**
 * Yönetici: Doktor Yönetimi (/admin/doctors). Sahibi: İpek.
 * Ara rapor Bölüm 8: doktor ekleme, kurum ve poliklinikle ilişkilendirme
 * (Doctor, InstitutionDepartment, Person).
 *
 * Doktor ekleme neden tek transaction olmak ZORUNDA?
 *   Person (süper sınıf) ile Doctor (alt sınıf) ayrı tablolardır. 01_triggers.sql'deki
 *   özelleştirme trigger'ı "DOKTOR rolündeki kişinin Doctor satırı olmalı" kuralını (total
 *   özelleştirme) COMMIT anında denetler (DEFERRABLE INITIALLY DEFERRED). İki INSERT aynı
 *   transaction'da yapılınca COMMIT'te kural sağlanmış olur. Person tek başına commit edilseydi
 *   trigger reddederdi. Doctor INSERT'i başarısız olursa (ör. diploma no çakışması, geçersiz
 *   kurum-poliklinik çifti) ROLLBACK Person satırını da geri alır: yarım doktor oluşmaz.
 *
 * Doktor silinmez: muayene, randevu ve reçete kayıtları doktora RESTRICT ile bağlıdır
 * (00_schema.sql). Kurum/poliklinik değiştirilebilir; geçmiş muayenelerin kurumu
 * Visit.institution_id'de ayrıca saklandığı için tarihsel kayıt bozulmaz.
 */
@Controller
public class DoctorController {

    static final List<String> TITLES = List.of("Dr.", "Uzm. Dr.", "Op. Dr.", "Doç. Dr.", "Prof. Dr.");
    static final List<String> GENDERS = List.of("KADIN", "ERKEK");
    private static final int MAX_ROWS = 300;

    private final Tx tx;

    public DoctorController(Tx tx) {
        this.tx = tx;
    }

    // ------------------------------------------------------------------
    // Liste + ekleme formu
    // ------------------------------------------------------------------
    @GetMapping("/admin/doctors")
    public String list(@RequestParam(required = false) Integer inst,
                       @RequestParam(required = false) Integer dept,
                       @RequestParam(required = false) String q,
                       Model model) throws SQLException {
        String name = q == null || q.isBlank() ? null : q.trim();
        tx.read(conn -> {
            // Filtreler isteğe bağlı: "? IS NULL OR ..." kalıbıyla tek sabit SQL.
            String sql = """
                SELECT d.person_id, d.title, p.first_name, p.last_name, d.diploma_no, p.email,
                       i.name AS institution_name, i.city, dep.name AS department_name,
                       (SELECT COUNT(*) FROM Visit v WHERE v.doctor_id = d.person_id) AS visit_count
                  FROM Doctor d
                  JOIN Person p       ON p.person_id       = d.person_id
                  JOIN Institution i  ON i.institution_id  = d.institution_id
                  JOIN Department dep ON dep.department_id = d.department_id
                 WHERE (CAST(? AS INT) IS NULL OR d.institution_id = ?)
                   AND (CAST(? AS INT) IS NULL OR d.department_id  = ?)
                   AND (CAST(? AS TEXT) IS NULL
                        OR (p.first_name || ' ' || p.last_name) ILIKE '%' || ? || '%')
                 ORDER BY i.city, i.name, dep.name, p.last_name, p.first_name
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                setIntOrNull(ps, 1, inst);
                setIntOrNull(ps, 2, inst);
                setIntOrNull(ps, 3, dept);
                setIntOrNull(ps, 4, dept);
                ps.setString(5, name);
                ps.setString(6, name);
                List<Map<String, Object>> rows = Rows.list(ps, MAX_ROWS + 1);
                model.addAttribute("truncated", rows.size() > MAX_ROWS);
                model.addAttribute("doctors", rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows);
            }
            model.addAttribute("institutions", institutions(conn));
            model.addAttribute("departments", departments(conn));
            model.addAttribute("pairsByInstitution", pairsByInstitution(conn));
            return null;
        });
        model.addAttribute("inst", inst);
        model.addAttribute("dept", dept);
        model.addAttribute("q", name);
        model.addAttribute("titles", TITLES);
        model.addAttribute("genders", GENDERS);
        model.addAttribute("maxRows", MAX_ROWS);
        return "admin/doctors";
    }

    /**
     * Doktor ekleme (Person + Doctor, tek transaction):
     *   BEGIN
     *   1. Girdiler doğrulanır (TC 11 hane, e-posta, şifre uzunluğu, doğum tarihi, unvan).
     *   2. TC no / e-posta / diploma no başka kayıtta var mı? (anlaşılır mesaj için önce bakılır;
     *      asıl güvence UNIQUE kısıtlarıdır)
     *   3. INSERT Person (role = 'DOKTOR') RETURNING person_id
     *   4. INSERT Doctor (kurum-poliklinik çifti InstitutionDepartment'ta olmalı: bileşik FK)
     *   COMMIT -> ertelenmiş özelleştirme trigger'ı burada çalışır.
     *   Herhangi bir hata -> ROLLBACK (Person satırı da geri alınır).
     */
    @PostMapping("/admin/doctors")
    public String create(@RequestParam String tcNo, @RequestParam String firstName,
                         @RequestParam String lastName, @RequestParam String birthDate,
                         @RequestParam(required = false) String gender, @RequestParam String phone,
                         @RequestParam String email, @RequestParam String password,
                         @RequestParam String diplomaNo, @RequestParam String title,
                         @RequestParam String placement, RedirectAttributes flash) {
        try {
            String fullName = title + " " + firstName.trim() + " " + lastName.trim();
            int id = tx.run("Doktor ekleme", conn -> {
                // 1. Doğrulama
                String tc = tcNo.trim();
                if (!tc.matches("\\d{11}")) throw new UserException("TC kimlik no 11 haneli olmalı.");
                String mail = email.trim().toLowerCase();
                if (!mail.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new UserException("Geçerli bir e-posta girin.");
                if (password.length() < 8) throw new UserException("İlk şifre en az 8 karakter olmalı.");
                LocalDate birth = parseBirthDate(birthDate);
                if (!TITLES.contains(title)) throw new UserException("Geçersiz unvan.");
                String g = gender == null || gender.isBlank() ? null : gender;
                if (g != null && !GENDERS.contains(g)) throw new UserException("Geçersiz cinsiyet.");
                String diploma = requireText(diplomaNo, "Diploma no");
                int[] place = parsePlacement(placement);

                // 2. Benzersizlik (anlaşılır mesaj için)
                if (count(conn, "SELECT COUNT(*) FROM Person WHERE tc_no = ?", tc) > 0)
                    throw new UserException("Bu TC kimlik no ile kayıtlı bir kişi zaten var.");
                if (count(conn, "SELECT COUNT(*) FROM Person WHERE email = ?", mail) > 0)
                    throw new UserException("Bu e-posta ile kayıtlı bir kişi zaten var.");
                if (count(conn, "SELECT COUNT(*) FROM Doctor WHERE diploma_no = ?", diploma) > 0)
                    throw new UserException("Bu diploma no ile kayıtlı bir doktor zaten var.");

                // 3. Person (süper sınıf)
                int personId;
                String personSql = """
                    INSERT INTO Person (tc_no, first_name, last_name, birth_date, gender,
                                        phone, email, password_hash, role)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DOKTOR')
                    RETURNING person_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(personSql)) {
                    ps.setString(1, tc);
                    ps.setString(2, requireText(firstName, "Ad"));
                    ps.setString(3, requireText(lastName, "Soyad"));
                    ps.setDate(4, Date.valueOf(birth));
                    ps.setString(5, g);
                    ps.setString(6, requireText(phone, "Telefon"));
                    ps.setString(7, mail);
                    ps.setString(8, PasswordHasher.hash(password));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        personId = rs.getInt(1);
                    }
                }
                // 4. Doctor (alt sınıf)
                String doctorSql = """
                    INSERT INTO Doctor (person_id, diploma_no, title, institution_id, department_id)
                    VALUES (?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement ps = conn.prepareStatement(doctorSql)) {
                    ps.setInt(1, personId);
                    ps.setString(2, diploma);
                    ps.setString(3, title);
                    ps.setInt(4, place[0]);
                    ps.setInt(5, place[1]);
                    ps.executeUpdate();
                }
                return personId;
            });
            flash.addFlashAttribute("success", fullName + " eklendi. Doktor, e-postası ve verdiğiniz ilk şifreyle giriş yapabilir.");
            return "redirect:/admin/doctors/" + id;
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
            return "redirect:/admin/doctors";
        }
    }

    // ------------------------------------------------------------------
    // Düzenleme: unvan, kurum ve poliklinik
    // ------------------------------------------------------------------
    @GetMapping("/admin/doctors/{id}")
    public String edit(@PathVariable int id, Model model, RedirectAttributes flash) throws SQLException {
        Map<String, Object> doctor = tx.read(conn -> {
            String sql = """
                SELECT d.person_id, d.title, d.diploma_no, d.institution_id, d.department_id,
                       p.first_name, p.last_name, p.tc_no, p.email, p.phone, p.birth_date, p.gender,
                       i.name AS institution_name, dep.name AS department_name,
                       (SELECT COUNT(*) FROM Visit v WHERE v.doctor_id = d.person_id) AS visit_count,
                       (SELECT COUNT(*) FROM Appointment a
                          JOIN DoctorSchedule s ON s.slot_id = a.slot_id
                         WHERE s.doctor_id = d.person_id AND a.status = 'ALINDI'
                           AND s.slot_start > LOCALTIMESTAMP)                 AS upcoming_count
                  FROM Doctor d
                  JOIN Person p       ON p.person_id       = d.person_id
                  JOIN Institution i  ON i.institution_id  = d.institution_id
                  JOIN Department dep ON dep.department_id = d.department_id
                 WHERE d.person_id = ?
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, id);
                return Rows.one(ps);
            }
        });
        if (doctor == null) {
            flash.addFlashAttribute("error", "Doktor bulunamadı.");
            return "redirect:/admin/doctors";
        }
        tx.read(conn -> {
            model.addAttribute("pairsByInstitution", pairsByInstitution(conn));
            return null;
        });
        model.addAttribute("doc", doctor);
        model.addAttribute("currentPlacement", doctor.get("institution_id") + ":" + doctor.get("department_id"));
        model.addAttribute("titles", TITLES);
        return "admin/doctor_edit";
    }

    /**
     * Unvan / kurum / poliklinik değiştirme. Doktorun gelecekte alınmış (ALINDI) randevuları
     * varsa ve kurum ya da poliklinik değişiyorsa yönetici bunu açıkça onaylamalıdır: bu
     * randevular doktorun yeni kurumunda görünür (randevu doktora bağlıdır). Geçmiş
     * muayenelerin kurumu Visit.institution_id'de sabit kalır.
     */
    @PostMapping("/admin/doctors/{id}")
    public String update(@PathVariable int id, @RequestParam String title, @RequestParam String placement,
                         @RequestParam(defaultValue = "false") boolean confirmMove,
                         RedirectAttributes flash) {
        try {
            String msg = tx.run("Doktor kurum/poliklinik güncelleme", conn -> {
                if (!TITLES.contains(title)) throw new UserException("Geçersiz unvan.");
                int[] place = parsePlacement(placement);
                int oldInst, oldDept;
                // Doktor satırını kilitle: aynı anda iki yönetici güncelleyemesin
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT institution_id, department_id FROM Doctor WHERE person_id = ? FOR UPDATE")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new UserException("Doktor bulunamadı.");
                        oldInst = rs.getInt(1);
                        oldDept = rs.getInt(2);
                    }
                }
                boolean moving = oldInst != place[0] || oldDept != place[1];
                if (moving && !confirmMove) {
                    long upcoming = count(conn, """
                        SELECT COUNT(*) FROM Appointment a JOIN DoctorSchedule s ON s.slot_id = a.slot_id
                         WHERE s.doctor_id = ? AND a.status = 'ALINDI' AND s.slot_start > LOCALTIMESTAMP
                        """, id);
                    if (upcoming > 0) {
                        throw new UserException("Doktorun " + upcoming + " gelecek randevusu var; bu randevular yeni "
                                + "kurumda görünecek. Devam etmek için onay kutusunu işaretleyin.");
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE Doctor SET title = ?, institution_id = ?, department_id = ? WHERE person_id = ?")) {
                    ps.setString(1, title);
                    ps.setInt(2, place[0]);
                    ps.setInt(3, place[1]);
                    ps.setInt(4, id);
                    ps.executeUpdate();
                }
                return moving ? "Doktor yeni kurum/polikliniğe taşındı." : "Doktor bilgileri güncellendi.";
            });
            flash.addFlashAttribute("success", msg);
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/admin/doctors/" + id;
    }

    // ------------------------------------------------------------------
    private static List<Map<String, Object>> institutions(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT institution_id, name, city FROM Institution ORDER BY city, name")) {
            return Rows.list(ps);
        }
    }

    private static List<Map<String, Object>> departments(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT department_id, name FROM Department ORDER BY name")) {
            return Rows.list(ps);
        }
    }

    /** Geçerli kurum-poliklinik çiftleri (InstitutionDepartment), kurum başlıkları altında. */
    private static Map<String, List<Map<String, Object>>> pairsByInstitution(Connection conn) throws SQLException {
        String sql = """
            SELECT x.institution_id, x.department_id, i.name AS institution_name, i.city,
                   dep.name AS department_name
              FROM InstitutionDepartment x
              JOIN Institution i  ON i.institution_id  = x.institution_id
              JOIN Department dep ON dep.department_id = x.department_id
             ORDER BY i.city, i.name, dep.name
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

    /** Formdaki "kurumId:poliklinikId" değerini ayırır. */
    private static int[] parsePlacement(String placement) {
        try {
            String[] parts = placement.split(":");
            return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
        } catch (RuntimeException e) {
            throw new UserException("Kurum ve poliklinik seçin.");
        }
    }

    private static LocalDate parseBirthDate(String raw) {
        try {
            LocalDate d = LocalDate.parse(raw);
            if (d.isAfter(LocalDate.now().minusYears(22)) || d.isBefore(LocalDate.now().minusYears(90))) {
                throw new UserException("Doğum tarihi geçerli bir doktor yaşına karşılık gelmiyor.");
            }
            return d;
        } catch (DateTimeParseException e) {
            throw new UserException("Doğum tarihi geçersiz.");
        }
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) throw new UserException(label + " boş olamaz.");
        return value.trim();
    }

    private static void setIntOrNull(PreparedStatement ps, int i, Integer v) throws SQLException {
        if (v == null) ps.setNull(i, Types.INTEGER); else ps.setInt(i, v);
    }

    private static long count(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
