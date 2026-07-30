package dev.inal.resume.agents;

import chat.giga.springai.GigaChatOptions;
import chat.giga.springai.api.chat.GigaChatApi;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.inal.resume.api.ChatRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Классифицирует последний запрос пользователя и выбирает специализированный узел.
 * Работает на GigaChat Lite: задача — выбор одной категории из короткого списка,
 * Pro здесь съедал бы заметную долю экономии от маршрутизации.
 */
@Component
public class RouterAgent {

    private static final Logger log = LoggerFactory.getLogger(RouterAgent.class);

    /** Роутеру хватает короткого хвоста диалога, чтобы понять контекст последнего вопроса. */
    private static final int MAX_ROUTER_MESSAGES = 4;

    private static final GigaChatOptions LITE_OPTIONS = GigaChatOptions.builder()
            .model(GigaChatApi.ChatModel.GIGA_CHAT)
            .temperature(0.0)
            .build();

    private static final String SYSTEM_PROMPT = """
            Ты — роутер запросов на сайте-резюме backend-разработчика Инала Туаева. \
            Классифицируй ПОСЛЕДНЕЕ сообщение посетителя (с учётом контекста диалога) в одну категорию:
            RESUME — опыт, навыки, стек, образование, карьера Инала; сравнение с вакансией
            PAGE — изменить страницу: тема/оформление/цвета, схема/диаграмма, таблица/график/визуализация, подсветить или перестроить модули
            CONTACT — назначить встречу/созвон, узнать о занятости/свободном времени Инала, обсудить оффер, передать сообщение Иналу, заказать разработку или консультацию
            WEB — нужна свежая информация из интернета: новости, события, сторонние компании, документация технологий
            SMALLTALK — приветствие, благодарность, болтовня, всё остальное

            Ответь СТРОГО JSON без markdown: {"category":"<КАТЕГОРИЯ>"}

            Примеры:
            Посетитель: Какой у Инала опыт с Kafka? → {"category":"RESUME"}
            Посетитель: Подходит ли он на вакансию сеньора? → {"category":"RESUME"}
            Посетитель: Сделай тему в стиле киберпанк → {"category":"PAGE"}
            Посетитель: Нарисуй схему микросервисной архитектуры → {"category":"PAGE"}
            Посетитель: Покажи опыт в виде графика → {"category":"PAGE"}
            Посетитель: Хочу обсудить оффер, давай созвонимся → {"category":"CONTACT"}
            Посетитель: Передай Иналу, что я жду ответа → {"category":"CONTACT"}
            Посетитель: Когда Инал свободен на этой неделе? → {"category":"CONTACT"}
            Посетитель: Он сейчас занят? → {"category":"CONTACT"}
            Посетитель: Что нового вышло в Spring Boot 4? → {"category":"WEB"}
            Посетитель: Привет! Что ты умеешь? → {"category":"SMALLTALK"}""";

    private static final String OWNER_CATEGORY = """

            OWNER — личные данные Инала: его календарь и встречи, его почта и письма, его Telegram, его мессенджер MAX, \
            статус/доступность его сайтов (inal.tuaev.ru, zpshka.ru) по watchdog-логам

            Примеры OWNER:
            Посетитель: Что у меня в календаре на завтра? → {"category":"OWNER"}
            Посетитель: Есть новые письма на почте? → {"category":"OWNER"}
            Посетитель: Что там непрочитанного в телеграме? → {"category":"OWNER"}
            Посетитель: Как там мои сайты, всё живо? → {"category":"OWNER"}
            Посетитель: zpshka.ru не падал сегодня? → {"category":"OWNER"}""";

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;

    public RouterAgent(ChatClient.Builder chatClientBuilder, ObjectMapper objectMapper) {
        this.chatClient = chatClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    public QuestionCategory classify(List<ChatRequest.Message> window, boolean owner) {
        List<ChatRequest.Message> tail = window.size() > MAX_ROUTER_MESSAGES
                ? window.subList(window.size() - MAX_ROUTER_MESSAGES, window.size())
                : window;
        String transcript = tail.stream()
                .map(m -> ("user".equals(m.role()) ? "Посетитель: " : "Секретарь: ") + m.text())
                .collect(Collectors.joining("\n"));

        String systemPrompt = owner ? SYSTEM_PROMPT + OWNER_CATEGORY : SYSTEM_PROMPT;
        String prompt = systemPrompt + "\n\nДИАЛОГ:\n" + transcript + "\n\nОтветь JSON.";

        log.info("Router request (owner={}): {}", owner, transcript);
        long start = System.currentTimeMillis();
        try {
            ChatResponse response = chatClient.prompt().user(prompt).options(LITE_OPTIONS).call().chatResponse();
            String raw = response != null && response.getResult() != null
                    ? response.getResult().getOutput().getText()
                    : null;
            log.info("Router response: {}", raw);
            QuestionCategory category = parse(raw, owner);
            logDecision(category, response, owner, System.currentTimeMillis() - start);
            return category;
        } catch (Exception e) {
            log.warn("Router classification failed, fallback to RESUME: {}", e.getMessage());
            return QuestionCategory.RESUME;
        }
    }

    private QuestionCategory parse(String raw, boolean owner) {
        if (raw == null) {
            log.warn("Router returned empty answer, fallback to RESUME");
            return QuestionCategory.RESUME;
        }
        int a = raw.indexOf('{');
        int b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) {
            log.warn("Router answer has no JSON ({}), fallback to RESUME", raw);
            return QuestionCategory.RESUME;
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(raw.substring(a, b + 1), new TypeReference<>() {});
            String name = String.valueOf(parsed.get("category")).trim().toUpperCase();
            QuestionCategory category = QuestionCategory.valueOf(name);
            if (category == QuestionCategory.OWNER && !owner) {
                log.warn("Router chose OWNER for non-owner visitor, fallback to RESUME");
                return QuestionCategory.RESUME;
            }
            return category;
        } catch (Exception e) {
            log.warn("Router answer not parseable ({}), fallback to RESUME", raw);
            return QuestionCategory.RESUME;
        }
    }

    private void logDecision(QuestionCategory category, ChatResponse response, boolean owner, long tookMs) {
        Usage usage = response != null && response.getMetadata() != null
                ? response.getMetadata().getUsage()
                : null;
        if (usage != null) {
            log.info("Router: category={} (owner={}, took={} ms, usage prompt={} completion={} total={})",
                    category, owner, tookMs,
                    usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
        } else {
            log.info("Router: category={} (owner={}, took={} ms)", category, owner, tookMs);
        }
    }
}
