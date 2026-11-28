package tr.edu.etu.bil372.health.common;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Tüm roller: "Giriş ve Profil" menüsü.
 * Modül sahipleri için örnek kalıp: okuma (tx.read) + güncelleme (tx.run) +
 * hata mesajını kullanıcıya gösterme (SqlErrors).
 */
@Controller
public class ProfileController {

    private final Tx tx;

    public ProfileController(Tx tx) {
        this.tx = tx;
    }

    @GetMapping("/profile")
    public String show(HttpSession session, Model model) throws SQLException {
        CurrentUser user = (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
        Map<String, Object> p = tx.read(conn -> {
            String sql = """
                SELECT tc_no, first_name, last_name, birth_date, gender, phone, email, role
                  FROM Person WHERE person_id = ?
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, user.personId());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (String col : new String[]{"tc_no", "first_name", "last_name", "birth_date",
                            "gender", "phone", "email", "role"}) {
                        row.put(col, rs.getObject(col));
                    }
                    return row;
                }
            }
        });
        model.addAttribute("p", p);
        return "common/profile";
    }

    @PostMapping("/profile")
    public String update(@RequestParam String phone, @RequestParam String email,
                         HttpSession session, RedirectAttributes flash) {
        CurrentUser user = (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
        try {
            tx.run("Profil güncelleme", conn -> {
                if (phone.isBlank() || email.isBlank()) {
                    throw new UserException("Telefon ve e-posta boş olamaz.");
                }
                String sql = "UPDATE Person SET phone = ?, email = ? WHERE person_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, phone.trim());
                    ps.setString(2, email.trim().toLowerCase());
                    ps.setInt(3, user.personId());
                    return ps.executeUpdate();
                }
            });
            flash.addFlashAttribute("success", "Bilgileriniz güncellendi.");
        } catch (Exception e) {
            flash.addFlashAttribute("error", SqlErrors.message(e));
        }
        return "redirect:/profile";
    }
}
