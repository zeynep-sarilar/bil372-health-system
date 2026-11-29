package tr.edu.etu.bil372.health.common;

import jakarta.servlet.http.HttpSession;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Giriş, çıkış ve role göre ana sayfa yönlendirmesi. */
@Controller
public class AuthController {

    private final Tx tx;

    public AuthController(Tx tx) {
        this.tx = tx;
    }

    @GetMapping("/login")
    public String loginForm() {
        return "common/login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String username, @RequestParam String password,
                        HttpSession session, Model model) throws SQLException {
        // Kullanıcı e-posta ya da TC kimlik no ile giriş yapabilir.
        // PreparedStatement: kullanıcı girdisi SQL metnine eklenmez, parametre olarak gönderilir
        // (SQL injection'a karşı koruma).
        CurrentUser user = tx.read(conn -> {
            String sql = """
                SELECT person_id, first_name, last_name, role, password_hash
                  FROM Person
                 WHERE email = ? OR tc_no = ?
                """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, username.trim().toLowerCase());
                ps.setString(2, username.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && PasswordHasher.verify(password, rs.getString("password_hash"))) {
                        return new CurrentUser(rs.getInt("person_id"),
                                rs.getString("first_name") + " " + rs.getString("last_name"),
                                Role.valueOf(rs.getString("role")));
                    }
                    return null;
                }
            }
        });
        if (user == null) {
            model.addAttribute("error", "E-posta/TC kimlik no veya şifre hatalı.");
            model.addAttribute("username", username);
            return "common/login";
        }
        session.setAttribute(CurrentUser.SESSION_KEY, user);
        return "redirect:" + user.role().pathPrefix();
    }

    @PostMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/login";
    }

    @GetMapping("/")
    public String root(HttpSession session) {
        CurrentUser user = (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
        return "redirect:" + user.role().pathPrefix();
    }

    /** Rol ana sayfaları: menü kartları. */
    @GetMapping({"/patient", "/doctor", "/admin"})
    public String home() {
        return "common/home";
    }
}
