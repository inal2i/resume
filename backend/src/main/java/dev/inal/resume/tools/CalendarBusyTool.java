package dev.inal.resume.tools;

import dev.inal.resume.service.CalendarService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Занятость Инала для незалогиненных посетителей — в отличие от {@link CalendarEventsTool},
 * отдаёт только интервалы времени, без названий и деталей событий.
 */
@Component
public class CalendarBusyTool {

    private static final Logger log = LoggerFactory.getLogger(CalendarBusyTool.class);

    private static final int WORKDAYS_AHEAD = 2;

    private final CalendarService calendarService;

    public CalendarBusyTool(CalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @Tool(description = """
            Периоды занятости Инала на ближайшие 2 рабочих дня в рабочие часы (10:00-18:00 МСК): \
            только интервалы времени, без названий и деталей встреч. Используй, чтобы подсказать \
            посетителю, когда Инал свободен для звонка/встречи.
            """)
    public Object getBusyPeriods() {
        try {
            List<CalendarService.BusyPeriod> periods = calendarService.getBusyPeriods(WORKDAYS_AHEAD);
            log.info("Busy periods tool call: {} period(s) returned", periods.size());
            return periods;
        } catch (Exception e) {
            log.error("Failed to fetch busy periods: {}", e.getMessage(), e);
            return Map.of("error", "Не удалось получить занятость календаря: " + e.getMessage());
        }
    }
}
