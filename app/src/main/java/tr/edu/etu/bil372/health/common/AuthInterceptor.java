package tr.edu.etu.bil372.health.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Her istekten önce çalışır:
 *  1. Oturum yoksa /login'e yönlendirir.
 *  2. /patient/**, /doctor/**, /admin/** yollarına yalnızca ilgili rol girebilir (403).
 * Uygulama katmanındaki bu denetim, veritabanındaki rol yetkilerine (04_roles.sql) ek bir katmandır.
 */
public class AuthInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        HttpSession session = req.getSession(false);
        CurrentUser user = session == null ? null : (CurrentUser) session.getAttribute(CurrentUser.SESSION_KEY);
        if (user == null) {
            res.sendRedirect(req.getContextPath() + "/login");
            return false;
        }
        Role required = Role.forPath(req.getRequestURI().substring(req.getContextPath().length()));
        if (required != null && required != user.role()) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        return true;
    }
}
