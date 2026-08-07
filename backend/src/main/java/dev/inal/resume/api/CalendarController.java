package dev.inal.resume.api;

import dev.inal.resume.service.CalendarService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/calendar")
public class CalendarController {

    private static final Logger log = LoggerFactory.getLogger(CalendarController.class);
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private final CalendarService calendarService;

    @Value("${app.base-url:https://inal.tuaev.ru}")
    private String baseUrl;

    public CalendarController(CalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @GetMapping("/slots")
    public ResponseEntity<?> slots(@RequestParam String date) {
        try {
            List<CalendarService.Slot> slots = calendarService.getAvailableSlots(LocalDate.parse(date));
            return ResponseEntity.ok(Map.of("slots", slots));
        } catch (Exception e) {
            log.error("Failed to load slots for date={}: {}", date, e.getMessage(), e);
            return ResponseEntity.ok(Map.of("slots", List.of()));
        }
    }

    @PostMapping("/book")
    public ResponseEntity<?> book(@RequestBody BookRequest req) {
        String email = req.email() != null ? req.email().trim() : "";
        if (!EMAIL_PATTERN.matcher(email).matches()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Некорректный email"));
        }
        try {
            int duration = req.durationMinutes() != null ? req.durationMinutes() : 60;
            String eventId = calendarService.bookSlot(
                    LocalDate.parse(req.date()), req.time(), duration, req.name(),
                    email, req.topic(), req.description());
            return ResponseEntity.ok(Map.of("success", true, "eventId", eventId));
        } catch (IllegalArgumentException e) {
            log.warn("Booking rejected date={} time={}: {}", req.date(), req.time(), e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("success", false, "error",
                    "Недопустимая длительность встречи — от 15 минут до 4 часов"));
        } catch (IllegalStateException e) {
            log.warn("Booking rejected date={} time={}: {}", req.date(), req.time(), e.getMessage());
            return ResponseEntity.status(409).body(Map.of("success", false, "error",
                    "Это время недоступно: занято, вне рабочих часов или уже прошло. Выберите другой слот"));
        } catch (java.time.format.DateTimeParseException e) {
            log.warn("Booking rejected date={} time={}: {}", req.date(), req.time(), e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("success", false, "error",
                    "Некорректная дата или время"));
        } catch (Exception e) {
            log.error("Booking failed date={} time={} name={}: {}", req.date(), req.time(), req.name(), e.getMessage(), e);
            return ResponseEntity.status(500).body(Map.of("success", false, "error",
                    "Не удалось забронировать встречу. Попробуйте позже"));
        }
    }

    /**
     * Страница подтверждения отмены — без побочных эффектов. Почтовые антивирусы и
     * генераторы превью автоматически переходят по GET-ссылкам из писем, поэтому само
     * удаление события выполняется только по POST с кнопки этой страницы.
     */
    @GetMapping(value = "/cancel/{eventId}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> cancelConfirm(@PathVariable String eventId,
                                                @RequestParam(name = "by", defaultValue = "guest") String by,
                                                @RequestParam(name = "token", required = false) String token) {
        boolean byOwner = "owner".equals(by);
        if (byOwner && !calendarService.isOwnerCancelTokenValid(eventId, token)) {
            log.warn("Owner cancel rejected for event {}: invalid token", eventId);
            return ResponseEntity.status(403)
                    .contentType(MediaType.TEXT_HTML)
                    .body(cancelPage("Ошибка", "Ссылка недействительна",
                            "Эта ссылка отмены недействительна. Используйте ссылку из письма-уведомления.", true));
        }
        String form = "<form method=\"post\" action=\"/api/calendar/cancel/" + escHtml(eventId) + "\" style=\"margin:0;\">"
                + "<input type=\"hidden\" name=\"by\" value=\"" + escHtml(by) + "\">"
                + (token != null ? "<input type=\"hidden\" name=\"token\" value=\"" + escHtml(token) + "\">" : "")
                + "<button type=\"submit\" class=\"card-btn\" style=\"border:none;cursor:pointer;font-family:inherit;\">"
                + "Да, отменить встречу</button></form>";
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(cancelPage("Отмена встречи", "Отменить встречу?",
                        byOwner
                            ? "Встреча будет удалена из календаря, гость получит уведомление об отмене."
                            : "Встреча будет удалена из календаря, Инал получит уведомление об отмене. "
                              + "Если передумали — просто закройте эту страницу.",
                        false, form));
    }

    @PostMapping(value = "/cancel/{eventId}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> cancel(@PathVariable String eventId,
                                         @RequestParam(name = "by", defaultValue = "guest") String by,
                                         @RequestParam(name = "token", required = false) String token) {
        boolean byOwner = "owner".equals(by);
        if (byOwner && !calendarService.isOwnerCancelTokenValid(eventId, token)) {
            log.warn("Owner cancel rejected for event {}: invalid token", eventId);
            return ResponseEntity.status(403)
                    .contentType(MediaType.TEXT_HTML)
                    .body(cancelPage("Ошибка", "Ссылка недействительна",
                            "Эта ссылка отмены недействительна. Используйте ссылку из письма-уведомления.", true));
        }
        try {
            CalendarService.CancelledEvent info = calendarService.cancelEvent(eventId, byOwner);
            String heading;
            String body;
            if (byOwner) {
                heading = "Встреча отменена";
                body = "Встреча с гостем <strong style=\"color:#f5f5f5;\">" + escHtml(info.guestName()) + "</strong> отменена и удалена из календаря."
                        + (info.guestEmail() != null && !info.guestEmail().isBlank()
                            ? " Уведомление отправлено на " + escHtml(info.guestEmail()) + "."
                            : " Email гостя не найден — уведомление не отправлено.");
            } else {
                heading = "Привет, " + escHtml(info.guestName()) + "!";
                body = "Ваша встреча с <strong style=\"color:#f5f5f5;\">Inal Tuaev</strong> успешно отменена. Событие удалено из календаря.";
            }
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_HTML)
                    .body(cancelPage("Встреча отменена", heading, body, false));
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            int code = e.getStatusCode();
            log.warn("Cancel event {}: HTTP {}", eventId, code);
            if (code == 404 || code == 410) {
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_HTML)
                        .body(cancelPage(
                                "Встреча не найдена",
                                "Встреча не найдена",
                                "Эта встреча уже была отменена ранее или не существует.",
                                true));
            }
            return ResponseEntity.status(500)
                    .contentType(MediaType.TEXT_HTML)
                    .body(cancelPage("Ошибка", "Что-то пошло не так", "Не удалось отменить встречу. Напишите нам: <a href=\"mailto:inal4353@mail.ru\" style=\"color:#6ee7b7;\">inal4353@mail.ru</a>", true));
        } catch (Exception e) {
            log.error("Cancel event {} failed: {}", eventId, e.getMessage(), e);
            return ResponseEntity.status(500)
                    .contentType(MediaType.TEXT_HTML)
                    .body(cancelPage("Ошибка", "Что-то пошло не так", "Не удалось отменить встречу. Напишите нам: <a href=\"mailto:inal4353@mail.ru\" style=\"color:#6ee7b7;\">inal4353@mail.ru</a>", true));
        }
    }

    private String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String cancelPage(String title, String heading, String body, boolean isError) {
        return cancelPage(title, heading, body, isError,
                "<a href=\"" + baseUrl + "\" class=\"card-btn\">← Вернуться на сайт</a>");
    }

    private String cancelPage(String title, String heading, String body, boolean isError, String actionHtml) {
        String accentColor = isError ? "#f87171" : "#6ee7b7";
        return """
                <!DOCTYPE html>
                <html lang="ru">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width,initial-scale=1">
                  <title>%s</title>
                  <style>
                    body { margin:0; padding:0; background:#0d0d0d; font-family:'Helvetica Neue',Helvetica,Arial,sans-serif; min-height:100vh; display:flex; align-items:center; justify-content:center; }
                    .card { width:100%%; max-width:480px; background:#161616; border:1px solid #2a2a2a; border-radius:14px; overflow:hidden; }
                    .card-header { background:#1a1a1a; padding:24px 32px; border-bottom:1px solid #2a2a2a; }
                    .card-body { padding:32px; }
                    .card-footer { padding:16px 32px; border-top:1px solid #2a2a2a; }
                    .card-label { font-size:13px; letter-spacing:.18em; text-transform:uppercase; color:%s; }
                    .card-heading { margin:0 0 16px; font-size:22px; font-weight:700; color:#f5f5f5; }
                    .card-text { margin:0 0 28px; font-size:15px; color:#a0a0a0; line-height:1.7; }
                    .card-btn { display:inline-block; padding:12px 24px; background:%s; color:#0d0d0d; font-size:14px; font-weight:700; text-decoration:none; border-radius:8px; letter-spacing:.06em; }
                    .card-meta { font-size:12px; color:#555; }
                    @media (max-width:540px) {
                      .card-header { padding:18px 20px; }
                      .card-body { padding:24px 20px; }
                      .card-footer { padding:14px 20px; }
                      .card-heading { font-size:19px; }
                      .card-btn { display:block; text-align:center; }
                    }
                  </style>
                </head>
                <body>
                  <div style="width:100%%;padding:32px 16px;box-sizing:border-box;display:flex;justify-content:center;">
                    <div class="card">
                      <div class="card-header">
                        <span class="card-label">// CALENDAR · %s</span>
                      </div>
                      <div class="card-body">
                        <p class="card-heading">%s</p>
                        <p class="card-text">%s</p>
                        %s
                      </div>
                      <div class="card-footer">
                        <span class="card-meta">inal.tuaev.ru · Inal Tuaev · Backend Developer</span>
                      </div>
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(title, accentColor, accentColor, title.toUpperCase(), heading, body, actionHtml);
    }
}
