package dev.inal.resume.tools;

import dev.inal.resume.service.WebSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class WebSearchTool {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTool.class);

    private final WebSearchService webSearchService;

    public WebSearchTool(WebSearchService webSearchService) {
        this.webSearchService = webSearchService;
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
            return results;
        } catch (Exception e) {
            log.error("Web search failed for query '{}': {}", query, e.getMessage(), e);
            return Map.of("error", "Не удалось выполнить поиск: " + e.getMessage());
        }
    }
}
