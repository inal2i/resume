package dev.inal.resume.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Читает лог независимого health-check процесса ({@code backend/watchdog/watchdog.py})
 * и строит сводку по сайтам inal.tuaev.ru и zpshka.ru. Актуально только на проде,
 * где watchdog реально запущен рядом с приложением.
 */
@Service
public class WatchdogService {

    private static final Logger log = LoggerFactory.getLogger(WatchdogService.class);

    private static final Pattern LINE_PATTERN =
            Pattern.compile("^\\[(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})](?: \\[([^\\]]+)])? (.*)$");
    private static final Pattern FAILURE_COUNT_PATTERN = Pattern.compile("\\((\\d+)/\\d+\\)");
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Сколько байт с конца файла читать — с запасом на несколько сотен последних проверок. */
    private static final long TAIL_BYTES = 500_000;
    private static final int MAX_RECENT_EVENTS = 10;
    /** При интервале проверки по умолчанию 5 мин это ~4 пропущенных цикла подряд. */
    private static final Duration STALE_THRESHOLD = Duration.ofMinutes(20);

    @Value("${app.watchdog.log-path:/home/historeel/resume/watchdog.log}")
    private String logPath;

    public record SiteStatus(String name, String status, String lastCheckTime, boolean stale,
                              int consecutiveFailures, String lastError, String lastAlertTime) {}

    public record WatchdogReport(List<SiteStatus> sites, List<String> recentEvents, String error) {}

    public WatchdogReport getStatus() {
        Path path = Path.of(logPath);
        if (!Files.exists(path)) {
            log.warn("Watchdog log not found at {}", logPath);
            return new WatchdogReport(List.of(), List.of(),
                    "Лог watchdog не найден по пути " + logPath + " (актуально только для продакшена)");
        }

        List<String> lines;
        try {
            lines = tail(path);
        } catch (IOException e) {
            log.error("Failed to read watchdog log: {}", e.getMessage(), e);
            return new WatchdogReport(List.of(), List.of(), "Не удалось прочитать лог watchdog: " + e.getMessage());
        }

        Map<String, SiteState> sites = new LinkedHashMap<>();
        List<String> recentEvents = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (String rawLine : lines) {
            Matcher m = LINE_PATTERN.matcher(rawLine);
            if (!m.matches()) {
                continue;
            }
            String timestamp = m.group(1);
            String site = m.group(2);
            String message = m.group(3);
            if (site == null) {
                continue; // строки без привязки к сайту (задержка старта, ошибка SMTP) — не по сайтам
            }

            SiteState state = sites.computeIfAbsent(site, s -> new SiteState());

            if (message.equals("OK") || message.startsWith("Сбой проверки")) {
                state.lastCheckTime = timestamp;
                if (message.equals("OK")) {
                    state.status = "OK";
                    state.consecutiveFailures = 0;
                    state.lastError = null;
                } else {
                    state.status = "DOWN";
                    state.lastError = message.replaceFirst("^Сбой проверки \\(\\d+/\\d+\\): ", "");
                    Matcher countMatcher = FAILURE_COUNT_PATTERN.matcher(message);
                    if (countMatcher.find()) {
                        state.consecutiveFailures = Integer.parseInt(countMatcher.group(1));
                    }
                    recentEvents.add(0, rawLine);
                }
            } else if (message.startsWith("Письмо отправлено") || message.startsWith("Сайт снова доступен")) {
                state.lastAlertTime = timestamp;
                recentEvents.add(0, rawLine);
            }
        }

        List<SiteStatus> result = new ArrayList<>();
        for (Map.Entry<String, SiteState> entry : sites.entrySet()) {
            SiteState s = entry.getValue();
            result.add(new SiteStatus(entry.getKey(), s.status, s.lastCheckTime, isStale(s.lastCheckTime, now),
                    s.consecutiveFailures, s.lastError, s.lastAlertTime));
        }

        if (recentEvents.size() > MAX_RECENT_EVENTS) {
            recentEvents = recentEvents.subList(0, MAX_RECENT_EVENTS);
        }

        log.info("Watchdog status parsed: {} site(s), {} recent event(s)", result.size(), recentEvents.size());
        return new WatchdogReport(result, recentEvents, null);
    }

    /** Нет свежих проверок дольше порога — сам watchdog-процесс мог упасть. */
    private boolean isStale(String lastCheckTime, LocalDateTime now) {
        if (lastCheckTime == null) {
            return true;
        }
        try {
            LocalDateTime parsed = LocalDateTime.parse(lastCheckTime, TIMESTAMP_FORMAT);
            return Duration.between(parsed, now).compareTo(STALE_THRESHOLD) > 0;
        } catch (Exception e) {
            return true;
        }
    }

    private List<String> tail(Path path) throws IOException {
        long size = Files.size(path);
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long start = Math.max(0, size - TAIL_BYTES);
            raf.seek(start);
            byte[] buf = new byte[(int) (size - start)];
            raf.readFully(buf);
            String content = new String(buf, StandardCharsets.UTF_8);
            List<String> lines = new ArrayList<>(List.of(content.split("\n", -1)));
            if (start > 0 && !lines.isEmpty()) {
                lines.remove(0); // первая строка после сдвига могла быть обрезана
            }
            return lines;
        }
    }

    private static class SiteState {
        String status = "UNKNOWN";
        String lastCheckTime;
        int consecutiveFailures;
        String lastError;
        String lastAlertTime;
    }
}
