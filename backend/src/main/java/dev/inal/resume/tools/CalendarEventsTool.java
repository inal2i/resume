package dev.inal.resume.tools;

import dev.inal.resume.service.CalendarService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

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
            До 5 ближайших событий календаря Инала на несколько дней вперёд, включая текущее \
            (inProgress=true): название, начало и конец (МСК).
            """)
    public Object getUpcomingEvents(
            @ToolParam(description = "на сколько дней вперёд смотреть, обычно 2", required = false) Integer daysAhead) {
        try {
            int capped = daysAhead != null && daysAhead > 0 ? daysAhead : DAYS_AHEAD;
            List<CalendarService.UpcomingEvent> events = calendarService.getUpcomingEvents(MAX_EVENTS, capped);
            log.info("Upcoming events tool call: {} event(s) returned", events.size());
            return events;
        } catch (Exception e) {
            log.error("Failed to fetch upcoming events: {}", e.getMessage(), e);
            return Map.of("error", "Не удалось получить события календаря: " + e.getMessage());
        }
    }
}
