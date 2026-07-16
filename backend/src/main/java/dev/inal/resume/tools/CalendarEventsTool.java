package dev.inal.resume.tools;

import dev.inal.resume.service.CalendarService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class CalendarEventsTool {

    private static final Logger log = LoggerFactory.getLogger(CalendarEventsTool.class);

    private static final int MAX_EVENTS = 5;
    private static final int DAYS_AHEAD = 2;

    private final CalendarService calendarService;

    public CalendarEventsTool(CalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @Tool(description = """
            Возвращает до 5 ближайших событий из календаря Инала в пределах следующих 2 дней, \
            включая событие, которое идёт прямо сейчас (inProgress = true). \
            Для каждого события: название, время начала и окончания (МСК).
            """)
    public List<CalendarService.UpcomingEvent> getUpcomingEvents() {
        try {
            List<CalendarService.UpcomingEvent> events = calendarService.getUpcomingEvents(MAX_EVENTS, DAYS_AHEAD);
            log.info("Upcoming events tool call: {} event(s) returned", events.size());
            return events;
        } catch (Exception e) {
            log.error("Failed to fetch upcoming events: {}", e.getMessage(), e);
            throw new IllegalStateException("Не удалось получить события календаря: " + e.getMessage());
        }
    }
}
