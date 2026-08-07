package dev.inal.resume.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Пер-IP лимит запросов к эндпоинтам, каждый вызов которых стоит денег
 * (GigaChat, Yandex STT/TTS) или создаёт события/письма (бронирование).
 * Фиксированное окно в 1 минуту: без него бот за ночь выжигает квоту GigaChat,
 * а /api/calendar/book позволяет рассылать письма на произвольные адреса.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private static final long WINDOW_MILLIS = 60_000;
    /** Порог, после которого чистим протухшие окна, — защита от роста Map на переборе IP. */
    private static final int CLEANUP_THRESHOLD = 10_000;

    private static final Map<String, Integer> LIMITS = Map.of(
            "/api/chat", 15,
            "/api/voice", 15,
            "/api/theme", 10,
            "/api/calendar/book", 5);

    private record Window(long start, AtomicInteger count) {}

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // getServletPath() декодирован и нормализован контейнером — по недекодированному
        // getRequestURI() фильтр обходился percent-encoding вида /api/%63hat
        Integer limit = LIMITS.get(request.getServletPath());
        if (limit == null) {
            filterChain.doFilter(request, response);
            return;
        }

        long now = System.currentTimeMillis();
        String key = clientIp(request) + " " + request.getServletPath();
        Window window = windows.compute(key, (k, old) ->
                old == null || now - old.start() >= WINDOW_MILLIS
                        ? new Window(now, new AtomicInteger())
                        : old);
        if (window.count().incrementAndGet() > limit) {
            log.warn("Rate limit exceeded: {} ({} req/min allowed)", key, limit);
            response.setStatus(429);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            // reply читает фронтенд-чат при !res.ok — посетитель увидит осмысленный текст
            response.getWriter().write("{\"reply\":\"Слишком много запросов подряд — подождите минуту "
                    + "и попробуйте снова.\",\"actions\":[],\"error\":\"rate_limited\"}");
            return;
        }

        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.entrySet().removeIf(e -> now - e.getValue().start() >= WINDOW_MILLIS);
        }
        filterChain.doFilter(request, response);
    }

    /**
     * X-Forwarded-For учитывается только когда запрос пришёл с локального прокси
     * (nginx на этом же сервере), и берётся последний элемент — его дописал сам
     * nginx ({@code $proxy_add_x_forwarded_for} добавляет реальный IP в конец),
     * а начало списка контролирует клиент. Иначе подделка заголовка давала бы
     * каждому запросу свежее окно лимита.
     */
    private String clientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank() && isLoopback(remoteAddr)) {
            String[] parts = forwarded.split(",");
            return parts[parts.length - 1].trim();
        }
        return remoteAddr;
    }

    private boolean isLoopback(String addr) {
        return "127.0.0.1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "::1".equals(addr);
    }
}
