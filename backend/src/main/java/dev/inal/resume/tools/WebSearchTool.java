package dev.inal.resume.tools;

import dev.inal.resume.service.WebSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class WebSearchTool {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTool.class);

    /** Источники, использованные в рамках текущего запроса (tool-calls выполняются в потоке запроса). */
    private static final ThreadLocal<List<Map<String, String>>> USED_SOURCES =
            ThreadLocal.withInitial(ArrayList::new);

    private final WebSearchService webSearchService;

    public WebSearchTool(WebSearchService webSearchService) {
        this.webSearchService = webSearchService;
    }

    /** Сбросить накопленные источники перед обработкой нового запроса. */
    public void resetSources() {
        USED_SOURCES.remove();
    }

    /** Источники, найденные за время обработки текущего запроса (без дублей по URL). */
    public List<Map<String, String>> collectedSources() {
        return List.copyOf(USED_SOURCES.get());
    }

    @Tool(description = """
            Поиск в интернете по произвольному запросу. \
            Возвращает до 5 результатов: заголовок, ссылку и краткое описание. \
            Используй, когда вопрос требует актуальной информации, которой нет в резюме: \
            новости, технологии, компании, документация, события.
            """)
    public Object searchWeb(String query) {
        try {
            List<WebSearchService.SearchResult> results = webSearchService.search(query);
            log.info("Web search tool call: query='{}', {} result(s)", query, results.size());
            if (results.isEmpty()) {
                return Map.of("info", "По запросу ничего не найдено, попробуй переформулировать.");
            }
            List<Map<String, String>> sources = USED_SOURCES.get();
            for (WebSearchService.SearchResult r : results) {
                if (sources.stream().noneMatch(s -> s.get("url").equals(r.url()))) {
                    sources.add(Map.of("title", r.title(), "url", r.url()));
                }
            }
            return results;
        } catch (Exception e) {
            log.error("Web search failed for query '{}': {}", query, e.getMessage(), e);
            return Map.of("error", "Не удалось выполнить поиск: " + e.getMessage());
        }
    }
}
