package dev.inal.resume.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Срабатывает только когда клиент реально прислал заголовок Authorization: Basic —
 * анонимные запросы без заголовка не считаются попыткой входа и до этого класса
 * не доходят (не 401, а обычный анонимный запрос). Каждую неверную попытку логирует
 * с username, IP и URI.
 *
 * Намеренно НЕ используется {@link org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint}:
 * он добавляет заголовок WWW-Authenticate, из-за которого браузер воспринимает 401 как
 * приглашение к нативному Basic-Auth диалогу и сам переотправляет запрос — при неверных
 * данных это уходит в бесконечный цикл ретраев (ERR_TOO_MANY_RETRIES). Фронтенд сам
 * ведёт логин через JSON, поэтому challenge-заголовок не нужен — просто обычный 401.
 */
@Component
public class LoggingBasicAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private static final Logger log = LoggerFactory.getLogger(LoggingBasicAuthenticationEntryPoint.class);

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                          AuthenticationException authException) throws IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, "Basic ", 0, 6)) {
            log.warn("Неудачная попытка входа владельца: user='{}', ip={}, uri={}, причина={}",
                    attemptedUsername(header.substring(6)), clientIp(request), request.getRequestURI(),
                    authException.getMessage());
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"unauthorized\"}");
    }

    private String attemptedUsername(String base64Credentials) {
        try {
            String decoded = new String(Base64.getDecoder().decode(base64Credentials), StandardCharsets.UTF_8);
            int idx = decoded.indexOf(':');
            return idx >= 0 ? decoded.substring(0, idx) : decoded;
        } catch (Exception e) {
            return "?";
        }
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) return forwarded.split(",")[0].trim();
        return request.getRemoteAddr();
    }
}
