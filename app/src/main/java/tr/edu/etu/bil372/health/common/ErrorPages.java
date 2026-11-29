package tr.edu.etu.bil372.health.common;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorViewResolver;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;

/**
 * 404: menüdeki henüz yazılmamış sayfalar için "yapım aşamasında" ve sayfanın sahibi.
 * 403: rolün yetkisi olmayan sayfa.
 */
@Component
public class ErrorPages implements ErrorViewResolver {

    @Override
    public ModelAndView resolveErrorView(HttpServletRequest req, HttpStatus status, Map<String, Object> model) {
        Object uri = req.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        String path = uri == null ? "" : uri.toString();
        if (status == HttpStatus.NOT_FOUND) {
            ModelAndView mv = new ModelAndView("error/404", Map.of("path", path), status);
            Menu.Item item = Menu.findByUrl(path);
            if (item != null) mv.addObject("item", item);
            return mv;
        }
        if (status == HttpStatus.FORBIDDEN) {
            return new ModelAndView("error/403", Map.of("path", path), status);
        }
        return null;   // diğer hatalar: templates/error.html
    }
}
