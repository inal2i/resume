package dev.inal.resume.tools;

import dev.inal.resume.service.WatchdogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

@Component
public class WatchdogTool {

    private static final Logger log = LoggerFactory.getLogger(WatchdogTool.class);

    private final WatchdogService watchdogService;

    public WatchdogTool(WatchdogService watchdogService) {
        this.watchdogService = watchdogService;
    }

    @Tool(description = """
            Статус сайтов inal.tuaev.ru и zpshka.ru по логам независимого watchdog-процесса на проде: \
            текущий статус (OK/DOWN), время последней проверки, «протух» ли мониторинг (нет свежих \
            проверок), число подряд неудачных проверок, последняя ошибка, время последнего письма-алерта, \
            плюс последние заметные события (сбои, письма) из лога.
            """)
    public Object getWatchdogStatus() {
        WatchdogService.WatchdogReport report = watchdogService.getStatus();
        log.info("Watchdog status tool call: {} site(s), error={}", report.sites().size(), report.error());
        return report;
    }
}
