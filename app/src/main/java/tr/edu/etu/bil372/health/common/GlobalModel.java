package tr.edu.etu.bil372.health.common;

import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Her sayfanın şablonuna oturumdaki kullanıcıyı ve menüsünü ekler (üst menü için). */
@ControllerAdvice
public class GlobalModel {

    @ModelAttribute("currentUser")
    public CurrentUser currentUser(HttpSession session) {
        return (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
    }

    @ModelAttribute("menu")
    public java.util.List<Menu.Item> menu(HttpSession session) {
        CurrentUser u = (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
        return u == null ? java.util.List.of() : Menu.forRole(u.role());
    }
}
