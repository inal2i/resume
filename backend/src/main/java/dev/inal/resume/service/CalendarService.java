package dev.inal.resume.service;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.DateTime;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.CalendarScopes;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventDateTime;
import com.google.api.services.calendar.model.Events;
import com.google.api.services.calendar.model.FreeBusyCalendar;
import com.google.api.services.calendar.model.FreeBusyRequest;
import com.google.api.services.calendar.model.FreeBusyRequestItem;
import com.google.api.services.calendar.model.FreeBusyResponse;
import com.google.api.services.calendar.model.TimePeriod;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.GoogleCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import jakarta.mail.internet.MimeMessage;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class CalendarService {

    private static final Logger log = LoggerFactory.getLogger(CalendarService.class);
    private static final String CALENDAR_ID = "inaltuaev@gmail.com";
    private static final String OWNER_EMAIL = "inal4353@mail.ru";
    private static final String TIME_ZONE = "Europe/Moscow";
    private static final int WORK_HOUR_START = 10;
    private static final int WORK_HOUR_END = 18;
    public static final int MIN_DURATION_MINUTES = 15;
    public static final int MAX_DURATION_MINUTES = 240;

    /** Свободный слот: время начала и сколько минут доступно до следующего события / конца дня. */
    public record Slot(String time, int maxDuration) {}

    /** Период занятости (без названия и деталей события) — для незалогиненных посетителей. */
    public record BusyPeriod(String date, String start, String end) {}

    private volatile Calendar client;
    private final JavaMailSender mailSender;

    @Value("${app.base-url:http://localhost:8080}")
    private String baseUrl;

    /** Секрет для подписи owner-ссылок отмены (env CANCEL_SECRET); без него owner-ссылки не работают. */
    @Value("${app.cancel-secret:}")
    private String cancelSecret;

    public CalendarService(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    /**
     * Ленивая инициализация Google-клиента: отсутствующий или битый сервисный аккаунт
     * не должен валить старт всего приложения — без календаря сайт продолжает работать,
     * а при исправлении окружения следующая попытка инициализации может пройти успешно.
     */
    private Calendar client() throws Exception {
        Calendar current = client;
        if (current != null) return current;
        synchronized (this) {
            if (client == null) {
                InputStream is = saJsonStream();
                if (is == null) {
                    throw new IllegalStateException("Календарь недоступен: нет ни файла "
                            + "google-calendar-sa.json в ресурсах, ни переменной GOOGLE_SA_JSON");
                }
                GoogleCredentials credentials = GoogleCredentials
                        .fromStream(is)
                        .createScoped(CalendarScopes.CALENDAR);
                client = new Calendar.Builder(
                        GoogleNetHttpTransport.newTrustedTransport(),
                        GsonFactory.getDefaultInstance(),
                        new HttpCredentialsAdapter(credentials)
                ).setApplicationName("Resume Calendar").build();
            }
            return client;
        }
    }

    private static InputStream saJsonStream() {
        String b64 = System.getenv("GOOGLE_SA_JSON");
        if (b64 != null && !b64.isBlank()) {
            return new ByteArrayInputStream(Base64.getDecoder().decode(b64.trim()));
        }
        return CalendarService.class.getResourceAsStream("/google-calendar-sa.json");
    }

    public List<Slot> getAvailableSlots(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) return Collections.emptyList();

        ZoneId zone = ZoneId.of(TIME_ZONE);
        ZonedDateTime dayStart = date.atTime(WORK_HOUR_START, 0).atZone(zone);
        ZonedDateTime dayEnd = date.atTime(WORK_HOUR_END, 0).atZone(zone);

        List<TimePeriod> busy;
        try {
            busy = fetchBusy(dayStart, dayEnd);
        } catch (Exception e) {
            log.error("FreeBusy query failed for date={}: {}", date, e.getMessage(), e);
            busy = Collections.emptyList();
        }

        ZonedDateTime now = ZonedDateTime.now(zone);
        List<Slot> slots = new ArrayList<>();
        ZonedDateTime slotStart = dayStart;
        while (!slotStart.plusMinutes(MIN_DURATION_MINUTES).isAfter(dayEnd)) {
            if (!slotStart.isBefore(now.plusMinutes(30))) {
                int free = freeMinutesFrom(busy, slotStart, dayEnd);
                if (free >= MIN_DURATION_MINUTES) {
                    slots.add(new Slot(
                            slotStart.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")),
                            Math.min(free, MAX_DURATION_MINUTES)));
                }
            }
            slotStart = slotStart.plusMinutes(30);
        }
        return slots;
    }

    /**
     * Периоды занятости (только время, без названий/деталей) на ближайшие {@code workdaysAhead}
     * рабочих дней, в рамках рабочих часов ({@link #WORK_HOUR_START}—{@link #WORK_HOUR_END}).
     * Предназначено для незалогиненных посетителей — в отличие от {@link #getUpcomingEvents},
     * не раскрывает содержимое календаря.
     */
    public List<BusyPeriod> getBusyPeriods(int workdaysAhead) {
        ZoneId zone = ZoneId.of(TIME_ZONE);
        DateTimeFormatter dateFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy");
        DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("HH:mm");

        List<LocalDate> workdays = new ArrayList<>();
        LocalDate date = LocalDate.now(zone);
        while (workdays.size() < workdaysAhead) {
            DayOfWeek dow = date.getDayOfWeek();
            if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY) workdays.add(date);
            date = date.plusDays(1);
        }

        // Один FreeBusy-запрос на весь диапазон вместо запроса на каждый день —
        // меньше латентность и обращений к квоте Google API; нарезка по дням локальная
        List<TimePeriod> busy;
        try {
            busy = fetchBusy(workdays.get(0).atTime(WORK_HOUR_START, 0).atZone(zone),
                    workdays.get(workdays.size() - 1).atTime(WORK_HOUR_END, 0).atZone(zone));
        } catch (Exception e) {
            log.error("FreeBusy query failed for range {}..{}: {}",
                    workdays.get(0), workdays.get(workdays.size() - 1), e.getMessage(), e);
            return List.of();
        }

        List<BusyPeriod> result = new ArrayList<>();
        for (LocalDate day : workdays) {
            ZonedDateTime dayStart = day.atTime(WORK_HOUR_START, 0).atZone(zone);
            ZonedDateTime dayEnd = day.atTime(WORK_HOUR_END, 0).atZone(zone);
            for (TimePeriod p : busy) {
                ZonedDateTime bs = Instant.ofEpochMilli(p.getStart().getValue()).atZone(zone);
                ZonedDateTime be = Instant.ofEpochMilli(p.getEnd().getValue()).atZone(zone);
                ZonedDateTime s = bs.isBefore(dayStart) ? dayStart : bs;
                ZonedDateTime e = be.isAfter(dayEnd) ? dayEnd : be;
                if (e.isAfter(s)) {
                    result.add(new BusyPeriod(day.format(dateFmt), s.format(timeFmt), e.format(timeFmt)));
                }
            }
        }
        return result;
    }

    /** Сколько минут свободно начиная с start — до ближайшего занятого периода или конца дня. */
    private int freeMinutesFrom(List<TimePeriod> busy, ZonedDateTime start, ZonedDateTime dayEnd) {
        Instant s = start.toInstant();
        Instant limit = dayEnd.toInstant();
        for (TimePeriod p : busy) {
            Instant bs = Instant.ofEpochMilli(p.getStart().getValue());
            Instant be = Instant.ofEpochMilli(p.getEnd().getValue());
            if (be.isAfter(s) && !bs.isAfter(s)) return 0;
            if (bs.isAfter(s) && bs.isBefore(limit)) limit = bs;
        }
        return (int) Duration.between(s, limit).toMinutes();
    }

    private List<TimePeriod> fetchBusy(ZonedDateTime from, ZonedDateTime to) throws Exception {
        FreeBusyRequest req = new FreeBusyRequest()
                .setTimeMin(new DateTime(from.toInstant().toEpochMilli()))
                .setTimeMax(new DateTime(to.toInstant().toEpochMilli()))
                .setItems(List.of(new FreeBusyRequestItem().setId(CALENDAR_ID)));
        FreeBusyResponse resp = client().freebusy().query(req).execute();
        FreeBusyCalendar cal = resp.getCalendars().get(CALENDAR_ID);
        return (cal != null && cal.getBusy() != null) ? cal.getBusy() : Collections.emptyList();
    }

    private boolean isBusy(List<TimePeriod> busy, Instant slotStart, Instant slotEnd) {
        return busy.stream().anyMatch(p -> {
            Instant bs = Instant.ofEpochMilli(p.getStart().getValue());
            Instant be = Instant.ofEpochMilli(p.getEnd().getValue());
            return bs.isBefore(slotEnd) && be.isAfter(slotStart);
        });
    }

    /**
     * Books a slot and returns the Google Calendar event ID.
     * Повторяет все ограничения {@link #getAvailableSlots} (рабочие дни и часы, не в прошлом):
     * запрос может прийти напрямую в API мимо UI со слотами. {@code synchronized} закрывает
     * гонку check-then-insert — два одновременных запроса на один слот прошли бы оба.
     */
    public synchronized String bookSlot(LocalDate date, String time, int durationMinutes,
                           String name, String email, String topic, String description) throws Exception {
        if (durationMinutes < MIN_DURATION_MINUTES || durationMinutes > MAX_DURATION_MINUTES) {
            throw new IllegalArgumentException("Duration must be between " + MIN_DURATION_MINUTES
                    + " and " + MAX_DURATION_MINUTES + " minutes");
        }
        DayOfWeek dow = date.getDayOfWeek();
        if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
            throw new IllegalStateException("Slot " + date + " falls on a weekend");
        }
        ZoneId zone = ZoneId.of(TIME_ZONE);
        ZonedDateTime start = date.atTime(LocalTime.parse(time)).atZone(zone);
        ZonedDateTime end = start.plusMinutes(durationMinutes);

        if (start.isBefore(date.atTime(WORK_HOUR_START, 0).atZone(zone))
                || end.isAfter(date.atTime(WORK_HOUR_END, 0).atZone(zone))) {
            throw new IllegalStateException("Slot " + date + " " + time + " + " + durationMinutes + "m is outside working hours");
        }
        if (start.isBefore(ZonedDateTime.now(zone).plusMinutes(30))) {
            throw new IllegalStateException("Slot " + date + " " + time + " is in the past or less than 30 minutes away");
        }
        // Проверка занятости не должна валить бронирование при сбое FreeBusy —
        // деградируем так же, как getAvailableSlots
        List<TimePeriod> busy;
        try {
            busy = fetchBusy(start, end);
        } catch (Exception e) {
            log.warn("FreeBusy re-check failed for {} {}, booking without overlap check: {}", date, time, e.getMessage());
            busy = Collections.emptyList();
        }
        if (isBusy(busy, start.toInstant(), end.toInstant())) {
            throw new IllegalStateException("Slot " + date + " " + time + " overlaps an existing event");
        }

        // Тема попадает в первую строку описания — переносы строк сломали бы контракт парсинга
        topic = topic == null ? "" : topic.replaceAll("[\r\n]+", " ").trim();
        StringBuilder desc = new StringBuilder("Тема: ").append(topic).append("\nEmail гостя: ").append(email);
        if (description != null && !description.isBlank()) {
            desc.append("\n\nОписание:\n").append(description);
        }

        Event event = new Event()
                .setSummary("Встреча: " + name)
                .setDescription(desc.toString())
                .setExtendedProperties(new Event.ExtendedProperties()
                        .setPrivate(Map.of("guestEmail", email, "topic", topic)))
                .setStart(new EventDateTime()
                        .setDateTime(new DateTime(start.toInstant().toEpochMilli()))
                        .setTimeZone(TIME_ZONE))
                .setEnd(new EventDateTime()
                        .setDateTime(new DateTime(end.toInstant().toEpochMilli()))
                        .setTimeZone(TIME_ZONE));

        Event inserted = client().events().insert(CALENDAR_ID, event).execute();
        String eventId = inserted.getId();
        sendConfirmation(email, name, date, time, durationMinutes, topic, description, eventId);
        sendOwnerNotification(name, email, date, time, durationMinutes, topic, description, eventId);
        return eventId;
    }

    /** Предстоящее событие календаря; inProgress = событие уже началось, но ещё не закончилось. */
    public record UpcomingEvent(String title, String start, String end, boolean inProgress) {}

    /**
     * Возвращает до {@code maxCount} ближайших событий в окне {@code daysAhead} дней от текущего момента.
     * timeMin в Google API фильтрует по времени окончания, поэтому уже идущее событие попадает в выборку.
     */
    public List<UpcomingEvent> getUpcomingEvents(int maxCount, int daysAhead) throws Exception {
        ZoneId zone = ZoneId.of(TIME_ZONE);
        ZonedDateTime now = ZonedDateTime.now(zone);
        Events response = client().events().list(CALENDAR_ID)
                .setTimeMin(new DateTime(now.toInstant().toEpochMilli()))
                .setTimeMax(new DateTime(now.plusDays(daysAhead).toInstant().toEpochMilli()))
                .setSingleEvents(true)
                .setOrderBy("startTime")
                .setMaxResults(maxCount)
                .execute();
        List<Event> items = response.getItems() != null ? response.getItems() : Collections.emptyList();

        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
        List<UpcomingEvent> result = new ArrayList<>();
        for (Event e : items) {
            String title = e.getSummary() != null ? e.getSummary() : "(без названия)";
            // У событий «на весь день» заполнен только date, у обычных — dateTime
            if (e.getStart() != null && e.getStart().getDateTime() != null) {
                ZonedDateTime start = Instant.ofEpochMilli(e.getStart().getDateTime().getValue()).atZone(zone);
                ZonedDateTime end = e.getEnd() != null && e.getEnd().getDateTime() != null
                        ? Instant.ofEpochMilli(e.getEnd().getDateTime().getValue()).atZone(zone)
                        : null;
                boolean inProgress = !start.isAfter(now) && end != null && end.isAfter(now);
                result.add(new UpcomingEvent(title, start.format(fmt),
                        end != null ? end.format(fmt) : "", inProgress));
            } else if (e.getStart() != null && e.getStart().getDate() != null) {
                String startDay = e.getStart().getDate().toStringRfc3339();
                String endDay = e.getEnd() != null && e.getEnd().getDate() != null
                        ? e.getEnd().getDate().toStringRfc3339() : "";
                boolean inProgress = startDay.compareTo(now.toLocalDate().toString()) <= 0;
                result.add(new UpcomingEvent(title + " (весь день)", startDay, endDay, inProgress));
            }
        }
        return result;
    }

    /** Данные отменённой встречи, извлечённые из события календаря. */
    public record CancelledEvent(String guestName, String guestEmail, String topic,
                                 LocalDate date, String time, int durationMinutes) {}

    /** HMAC-подпись eventId — токен в owner-ссылке отмены. */
    private String ownerCancelToken(String eventId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(cancelSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(eventId.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign cancel token", e);
        }
    }

    public boolean isOwnerCancelTokenValid(String eventId, String token) {
        if (cancelSecret == null || cancelSecret.isBlank() || token == null || token.isBlank()) return false;
        return MessageDigest.isEqual(
                ownerCancelToken(eventId).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Deletes the event from Google Calendar and notifies the other party:
     * guest cancelled → email to owner, owner cancelled → email to guest.
     * Throws exception if event not found or already deleted.
     */
    public CancelledEvent cancelEvent(String eventId, boolean byOwner) throws Exception {
        Event event = client().events().get(CALENDAR_ID, eventId).execute();
        CancelledEvent info = parseEventInfo(event);
        client().events().delete(CALENDAR_ID, eventId).execute();
        log.info("Event {} cancelled by {} (guest: {})", eventId, byOwner ? "owner" : "guest", info.guestName());
        if (byOwner) {
            sendCancellationToGuest(info);
        } else {
            sendCancellationToOwner(info);
        }
        return info;
    }

    private CancelledEvent parseEventInfo(Event event) {
        String guestName = parseGuestName(event.getSummary());
        String guestEmail = null;
        String topic = "";
        // Источник истины — extendedProperties; описание события содержит свободный текст гостя
        // и парсится только как fallback для событий, созданных до появления extendedProperties
        Event.ExtendedProperties ext = event.getExtendedProperties();
        if (ext != null && ext.getPrivate() != null) {
            guestEmail = ext.getPrivate().get("guestEmail");
            topic = ext.getPrivate().getOrDefault("topic", "");
        }
        String desc = event.getDescription();
        if ((guestEmail == null || topic.isEmpty()) && desc != null) {
            // Первое совпадение побеждает: служебные строки записаны раньше текста гостя
            for (String line : desc.split("\n")) {
                if (topic.isEmpty() && line.startsWith("Тема: ")) topic = line.substring("Тема: ".length()).trim();
                else if (guestEmail == null && line.startsWith("Email гостя: ")) guestEmail = line.substring("Email гостя: ".length()).trim();
            }
        }
        LocalDate date = null;
        String time = "";
        int duration = 0;
        if (event.getStart() != null && event.getStart().getDateTime() != null) {
            ZonedDateTime start = Instant.ofEpochMilli(event.getStart().getDateTime().getValue())
                    .atZone(ZoneId.of(TIME_ZONE));
            date = start.toLocalDate();
            time = start.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"));
            if (event.getEnd() != null && event.getEnd().getDateTime() != null) {
                duration = (int) Duration.between(start.toInstant(),
                        Instant.ofEpochMilli(event.getEnd().getDateTime().getValue())).toMinutes();
            }
        }
        return new CancelledEvent(guestName, guestEmail, topic, date, time, duration);
    }

    private void sendCancellationToOwner(CancelledEvent e) {
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, false, "UTF-8");
            h.setFrom("inaltuaev@gmail.com", "Resume Calendar");
            h.setTo(OWNER_EMAIL);
            h.setSubject("Гость отменил встречу: " + e.guestName() + " · " + formatWhen(e));
            StringBuilder text = new StringBuilder()
                    .append("Гость отменил встречу.\n\n")
                    .append("Гость: ").append(e.guestName()).append("\n");
            if (e.guestEmail() != null) text.append("Email: ").append(e.guestEmail()).append("\n");
            text.append("Когда: ").append(formatWhen(e)).append(" (МСК)");
            if (e.durationMinutes() > 0) text.append(" · ").append(formatDuration(e.durationMinutes()));
            text.append("\nТема: ").append(e.topic()).append("\n\nСобытие удалено из календаря.");
            h.setText(text.toString(), false);
            mailSender.send(msg);
            log.info("Cancellation notice sent to owner {}", OWNER_EMAIL);
        } catch (Exception ex) {
            log.error("Failed to send cancellation notice to owner: {}", ex.getMessage(), ex);
        }
    }

    private void sendCancellationToGuest(CancelledEvent e) {
        if (e.guestEmail() == null || e.guestEmail().isBlank()) {
            log.warn("Cannot notify guest about cancellation: no email in event description");
            return;
        }
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, false, "UTF-8");
            h.setFrom("inaltuaev@gmail.com", "Inal Tuaev");
            h.setTo(e.guestEmail());
            h.setSubject("Встреча отменена · " + formatWhen(e));
            h.setText(buildCancelHtml(e), true);
            mailSender.send(msg);
            log.info("Cancellation notice sent to guest {}", e.guestEmail());
        } catch (Exception ex) {
            log.error("Failed to send cancellation notice to guest {}: {}", e.guestEmail(), ex.getMessage(), ex);
        }
    }

    private String formatWhen(CancelledEvent e) {
        String when = e.date() != null ? formatDate(e.date()) : "";
        if (!e.time().isEmpty()) when += (when.isEmpty() ? "" : " ") + e.time();
        return when;
    }

    private String buildCancelHtml(CancelledEvent e) {
        return """
                <!DOCTYPE html>
                <html lang="ru">
                <head><meta charset="UTF-8"></head>
                <body style="margin:0;padding:0;background:#0d0d0d;font-family:'Helvetica Neue',Helvetica,Arial,sans-serif;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="background:#0d0d0d;padding:40px 0;">
                    <tr><td align="center">
                      <table width="520" cellpadding="0" cellspacing="0" style="background:#161616;border:1px solid #2a2a2a;border-radius:14px;overflow:hidden;">
                        <tr>
                          <td style="background:#1a1a1a;padding:24px 32px;border-bottom:1px solid #2a2a2a;">
                            <span style="font-size:13px;letter-spacing:.18em;text-transform:uppercase;color:#f87171;">// CALENDAR · ВСТРЕЧА ОТМЕНЕНА</span>
                          </td>
                        </tr>
                        <tr>
                          <td style="padding:32px;">
                            <p style="margin:0 0 24px;font-size:22px;font-weight:700;color:#f5f5f5;">Привет, %s!</p>
                            <p style="margin:0 0 24px;font-size:15px;color:#a0a0a0;line-height:1.6;">К сожалению, <strong style="color:#f5f5f5;">Inal Tuaev</strong> отменил вашу встречу <strong style="color:#f5f5f5;">%s (МСК)</strong>%s.</p>
                            <p style="margin:0;font-size:13px;color:#a0a0a0;line-height:1.6;">Вы можете забронировать другое время на сайте или написать напрямую — <a href="mailto:inal4353@mail.ru" style="color:#6ee7b7;text-decoration:none;">inal4353@mail.ru</a></p>
                          </td>
                        </tr>
                        <tr>
                          <td style="padding:16px 32px;border-top:1px solid #2a2a2a;">
                            <span style="font-size:12px;color:#555;">inal.tuaev.ru · Inal Tuaev · Backend Developer</span>
                          </td>
                        </tr>
                      </table>
                    </td></tr>
                  </table>
                </body>
                </html>
                """.formatted(escapeHtml(e.guestName()), formatWhen(e),
                              e.topic().isEmpty() ? "" : " по теме «" + escapeHtml(e.topic()) + "»");
    }

    private String parseGuestName(String summary) {
        if (summary != null && summary.startsWith("Встреча: ")) {
            return summary.substring("Встреча: ".length());
        }
        return "Гость";
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    private void sendConfirmation(String to, String name, LocalDate date, String time, int durationMinutes,
                                   String topic, String description, String eventId) {
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, true, "UTF-8");
            h.setFrom("inaltuaev@gmail.com", "Inal Tuaev");
            h.setTo(to);
            h.setSubject("Встреча с Inal Tuaev · " + formatDate(date) + " " + time);
            h.setText(buildHtml(name, date, time, durationMinutes, topic, description, eventId), true);

            // ICS attachment for Apple Calendar / Outlook
            byte[] ics = buildIcs(date, LocalTime.parse(time), durationMinutes, topic).getBytes(StandardCharsets.UTF_8);
            h.addAttachment("meeting.ics", () -> new java.io.ByteArrayInputStream(ics), "text/calendar");

            mailSender.send(msg);
            log.info("Confirmation sent to {}", to);
        } catch (Exception e) {
            log.error("Failed to send confirmation to {}: {}", to, e.getMessage(), e);
        }
    }

    private void sendOwnerNotification(String guestName, String guestEmail, LocalDate date, String time,
                                        int durationMinutes, String topic, String description, String eventId) {
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, false, "UTF-8");
            h.setFrom("inaltuaev@gmail.com", "Resume Calendar");
            h.setTo(OWNER_EMAIL);
            h.setSubject("Новая встреча: " + guestName + " · " + formatDate(date) + " " + time);
            StringBuilder text = new StringBuilder()
                    .append("Забронирована новая встреча.\n\n")
                    .append("Гость: ").append(guestName).append("\n")
                    .append("Email: ").append(guestEmail).append("\n")
                    .append("Дата: ").append(formatDate(date)).append("\n")
                    .append("Время: ").append(time).append(" (МСК) · ").append(formatDuration(durationMinutes)).append("\n")
                    .append("Тема: ").append(topic).append("\n");
            if (description != null && !description.isBlank()) {
                text.append("\nОписание:\n").append(description).append("\n");
            }
            if (cancelSecret == null || cancelSecret.isBlank()) {
                log.warn("app.cancel-secret is not set — owner cancel link will not be valid");
            } else {
                text.append("\nОтменить встречу: ").append(baseUrl).append("/api/calendar/cancel/").append(eventId)
                        .append("?by=owner&token=").append(ownerCancelToken(eventId));
            }
            h.setText(text.toString(), false);
            mailSender.send(msg);
            log.info("Owner notification sent to {}", OWNER_EMAIL);
        } catch (Exception e) {
            log.error("Failed to send owner notification to {}: {}", OWNER_EMAIL, e.getMessage(), e);
        }
    }

    private String buildIcs(LocalDate date, LocalTime time, int durationMinutes, String topic) {
        ZoneId zone = ZoneId.of(TIME_ZONE);
        ZonedDateTime start = date.atTime(time).atZone(zone);
        ZonedDateTime end = start.plusMinutes(durationMinutes);
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
        String uid = "resume-meeting-" + date + "T" + time.format(DateTimeFormatter.ofPattern("HHmm")) + "@inaltuaev.ru";
        return "BEGIN:VCALENDAR\r\n" +
               "VERSION:2.0\r\n" +
               "PRODID:-//Inal Tuaev//Resume//RU\r\n" +
               "METHOD:REQUEST\r\n" +
               "BEGIN:VEVENT\r\n" +
               "UID:" + uid + "\r\n" +
               "DTSTART;TZID=" + TIME_ZONE + ":" + start.format(fmt) + "\r\n" +
               "DTEND;TZID=" + TIME_ZONE + ":" + end.format(fmt) + "\r\n" +
               "SUMMARY:Встреча с Inal Tuaev\r\n" +
               "DESCRIPTION:Тема: " + topic.replace("\n", "\\n") + "\r\n" +
               "ORGANIZER:mailto:inaltuaev@gmail.com\r\n" +
               "END:VEVENT\r\n" +
               "END:VCALENDAR\r\n";
    }

    private String buildGoogleCalendarUrl(LocalDate date, LocalTime time, int durationMinutes, String topic) {
        ZoneId zone = ZoneId.of(TIME_ZONE);
        ZonedDateTime start = date.atTime(time).atZone(zone);
        ZonedDateTime end = start.plusMinutes(durationMinutes);
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
        String startUtc = start.withZoneSameInstant(ZoneOffset.UTC).format(fmt);
        String endUtc = end.withZoneSameInstant(ZoneOffset.UTC).format(fmt);
        return "https://calendar.google.com/calendar/render?action=TEMPLATE"
                + "&text=" + URLEncoder.encode("Встреча с Inal Tuaev", StandardCharsets.UTF_8)
                + "&dates=" + startUtc + "%2F" + endUtc
                + "&details=" + URLEncoder.encode("Тема: " + topic, StandardCharsets.UTF_8);
    }

    private String buildHtml(String name, LocalDate date, String time, int durationMinutes, String topic,
                              String description, String eventId) {
        String[] MONTHS = {"янв","фев","мар","апр","май","июн","июл","авг","сен","окт","ноя","дек"};
        String dateStr = date.getDayOfMonth() + " " + MONTHS[date.getMonthValue() - 1] + " " + date.getYear();
        String googleCalUrl = buildGoogleCalendarUrl(date, LocalTime.parse(time), durationMinutes, topic);
        String cancelUrl = baseUrl + "/api/calendar/cancel/" + eventId;

        String descBlock = "";
        if (description != null && !description.isBlank()) {
            descBlock = "<tr><td style=\"padding:6px 0;\">"
                + "<span style=\"font-size:12px;letter-spacing:.12em;text-transform:uppercase;color:#6ee7b7;\">ОПИСАНИЕ</span><br>"
                + "<span style=\"font-size:14px;color:#f5f5f5;white-space:pre-wrap;\">" + escapeHtml(description) + "</span>"
                + "</td></tr>";
        }

        return """
                <!DOCTYPE html>
                <html lang="ru">
                <head><meta charset="UTF-8"></head>
                <body style="margin:0;padding:0;background:#0d0d0d;font-family:'Helvetica Neue',Helvetica,Arial,sans-serif;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="background:#0d0d0d;padding:40px 0;">
                    <tr><td align="center">
                      <table width="520" cellpadding="0" cellspacing="0" style="background:#161616;border:1px solid #2a2a2a;border-radius:14px;overflow:hidden;">
                        <tr>
                          <td style="background:#1a1a1a;padding:24px 32px;border-bottom:1px solid #2a2a2a;">
                            <span style="font-family:'Helvetica Neue',sans-serif;font-size:13px;letter-spacing:.18em;text-transform:uppercase;color:#6ee7b7;">// CALENDAR · ВСТРЕЧА ЗАБРОНИРОВАНА</span>
                          </td>
                        </tr>
                        <tr>
                          <td style="padding:32px;">
                            <p style="margin:0 0 24px;font-size:22px;font-weight:700;color:#f5f5f5;">Привет, %s!</p>
                            <p style="margin:0 0 24px;font-size:15px;color:#a0a0a0;line-height:1.6;">Встреча с <strong style="color:#f5f5f5;">Inal Tuaev</strong> подтверждена.</p>
                            <table width="100%%" cellpadding="0" cellspacing="0" style="background:#0d0d0d;border-radius:10px;padding:20px;margin-bottom:24px;">
                              <tr><td style="padding:6px 0;">
                                <span style="font-size:12px;letter-spacing:.12em;text-transform:uppercase;color:#6ee7b7;">ДАТА</span><br>
                                <span style="font-size:18px;font-weight:600;color:#f5f5f5;">%s</span>
                              </td></tr>
                              <tr><td style="padding:6px 0;">
                                <span style="font-size:12px;letter-spacing:.12em;text-transform:uppercase;color:#6ee7b7;">ВРЕМЯ</span><br>
                                <span style="font-size:18px;font-weight:600;color:#f5f5f5;">%s (МСК) · %s</span>
                              </td></tr>
                              <tr><td style="padding:6px 0;">
                                <span style="font-size:12px;letter-spacing:.12em;text-transform:uppercase;color:#6ee7b7;">ТЕМА</span><br>
                                <span style="font-size:15px;color:#f5f5f5;">%s</span>
                              </td></tr>
                              %s
                            </table>
                            <table width="100%%" cellpadding="0" cellspacing="0" style="margin-bottom:24px;">
                              <tr>
                                <td style="padding-right:8px;">
                                  <a href="%s" target="_blank"
                                     style="display:block;text-align:center;padding:12px 20px;background:#6ee7b7;color:#0d0d0d;font-size:14px;font-weight:700;text-decoration:none;border-radius:8px;letter-spacing:.06em;">
                                    Добавить в календарь
                                  </a>
                                </td>
                                <td style="padding-left:8px;">
                                  <a href="%s"
                                     style="display:block;text-align:center;padding:12px 20px;background:#1a1a1a;color:#a0a0a0;font-size:14px;font-weight:700;text-decoration:none;border-radius:8px;border:1px solid #3a3a3a;letter-spacing:.06em;">
                                    Отменить встречу
                                  </a>
                                </td>
                              </tr>
                            </table>
                            <p style="margin:0 0 4px;font-size:13px;color:#555;line-height:1.6;">Файл <em>meeting.ics</em> во вложении — откройте его, чтобы добавить встречу в Apple Calendar или Outlook.</p>
                            <p style="margin:0;font-size:13px;color:#a0a0a0;line-height:1.6;">Inal свяжется с вами перед встречей.<br>Вопросы — <a href="mailto:inal4353@mail.ru" style="color:#6ee7b7;text-decoration:none;">inal4353@mail.ru</a></p>
                          </td>
                        </tr>
                        <tr>
                          <td style="padding:16px 32px;border-top:1px solid #2a2a2a;">
                            <span style="font-size:12px;color:#555;">inal.tuaev.ru · Inal Tuaev · Backend Developer</span>
                          </td>
                        </tr>
                      </table>
                    </td></tr>
                  </table>
                </body>
                </html>
                """.formatted(escapeHtml(name), dateStr, time, formatDuration(durationMinutes),
                              escapeHtml(topic), descBlock, googleCalUrl, escapeHtml(cancelUrl));
    }

    private String formatDuration(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        if (h == 0) return m + " мин";
        return m == 0 ? h + " ч" : h + " ч " + m + " мин";
    }

    private String formatDate(LocalDate date) {
        String[] MONTHS = {"янв","фев","мар","апр","май","июн","июл","авг","сен","окт","ноя","дек"};
        return date.getDayOfMonth() + " " + MONTHS[date.getMonthValue() - 1] + " " + date.getYear();
    }
}
