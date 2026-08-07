package dev.inal.resume.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Поиск в интернете через HTML-версию DuckDuckGo (html.duckduckgo.com) — без API-ключей.
 */
@Service
public class WebSearchService {

    private static final Logger log = LoggerFactory.getLogger(WebSearchService.class);

    private static final String SEARCH_URL = "https://html.duckduckgo.com/html/?kl=ru-ru&q=";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:141.0) Gecko/20100101 Firefox/141.0";
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final int MAX_RESULTS = 5;

    private static final Pattern TITLE_LINK = Pattern.compile(
            "class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern SNIPPET = Pattern.compile(
            "class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public record SearchResult(String title, String url, String snippet) {}

    public List<SearchResult> search(String query) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(SEARCH_URL + URLEncoder.encode(query, StandardCharsets.UTF_8)))
                .timeout(TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.5")
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Поисковик вернул HTTP " + response.statusCode());
        }

        List<SearchResult> results = new ArrayList<>();
        // Каждый результат лежит в своём блоке result__body (класс составной: "links_main links_deep result__body")
        String[] blocks = response.body().split("result__body\"");
        for (int i = 1; i < blocks.length && results.size() < MAX_RESULTS; i++) {
            Matcher title = TITLE_LINK.matcher(blocks[i]);
            if (!title.find()) continue;

            String url = resolveUrl(title.group(1));
            if (url == null || url.contains("duckduckgo.com/y.js")) continue; // реклама

            Matcher snippet = SNIPPET.matcher(blocks[i]);
            String snippetText = snippet.find() ? cleanHtml(snippet.group(1)) : "";
            results.add(new SearchResult(cleanHtml(title.group(2)), url, snippetText));
        }
        if (results.isEmpty()) {
            // Парсер держится на вёрстке DDG: если её сменят, поиск начнёт молча возвращать
            // пусто — предупреждение в логе отличает это от честного «ничего не найдено»
            log.warn("DDG search returned HTTP 200 but no results parsed (query='{}', body {} chars, "
                    + "has result__body={}) — возможно, изменилась вёрстка", query,
                    response.body().length(), response.body().contains("result__body"));
        }
        return results;
    }

    /** Ссылки DDG обёрнуты в редирект //duckduckgo.com/l/?uddg=<url> — достаём оригинальный адрес. */
    private static String resolveUrl(String href) {
        String url = href.startsWith("//") ? "https:" + href : href;
        int uddg = url.indexOf("uddg=");
        if (uddg >= 0) {
            String encoded = url.substring(uddg + 5);
            int amp = encoded.indexOf('&');
            if (amp >= 0) encoded = encoded.substring(0, amp);
            url = URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        }
        return url.startsWith("http") ? url : null;
    }

    private static String cleanHtml(String html) {
        return html.replaceAll("<[^>]+>", "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#x27;", "'").replace("&nbsp;", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
