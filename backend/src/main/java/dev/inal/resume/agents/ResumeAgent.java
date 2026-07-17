package dev.inal.resume.agents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.inal.resume.api.ChatRequest;
import dev.inal.resume.config.ToolCallLimiter;
import dev.inal.resume.tools.CalendarEventsTool;
import dev.inal.resume.tools.EmailTool;
import dev.inal.resume.tools.MailboxTool;
import dev.inal.resume.tools.MaxTool;
import dev.inal.resume.tools.TelegramTool;
import dev.inal.resume.tools.WebSearchTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
public class ResumeAgent {

    private static final Logger log = LoggerFactory.getLogger(ResumeAgent.class);

    /**
     * Сколько последних сообщений диалога отправлять в GigaChat. Каждое обращение
     * оплачивается целиком (системный промпт + факты + история), поэтому без окна
     * стоимость длинного диалога растёт квадратично.
     */
    private static final int MAX_HISTORY_MESSAGES = 10;

    private static final String FACTS = """
            Туаев Инал Багратович, мужчина, 37 лет (род. 22.08.1988).
            Контакты: +7 (918) 8207802; inal4353@mail.ru (предпочтительно); Telegram @inal2i.
            Владикавказ. Гражданство РФ, разрешение на работу РФ. Переезд — нет, редкие командировки — да.
            Желаемая должность: Backend-разработчик. Занятость: полная/частичная/проектная. \
            Формат: на месте работодателя.
            Все места работы ниже выполнялись удалённо, независимо от города компании.
            Женат, двое детей. Языки: русский — родной, английский — B2.

            ОПЫТ — с 2016:

            08.2025—н.в. — Магнит OMNI (Иннополис, omni.magnit.ru), старший разработчик.
            Маркетплейс «Магнит Маркет»: backend-сервисы критического пути пользователя \
            (главная, карточка товара, корзина, чекаут, платежи).
            - Новый функционал; оптимизация: параллельная обработка запросов, SQL, кэширование.
            - Миграция сервисов: Spring Boot 2 -> 4, Java 11/17 -> 25.
            Стек: Java, Kotlin, Spring Boot, GraphQL, Kafka, PostgreSQL, Redis, OpenAPI, k8s, Grafana, Maven.

            04.2023—08.2025 (2 г 5 мес) — Т-Банк (Москва), старший разработчик.
            - Поддержка разных типов клиентов в микросервисе: переработка БД, бизнес-слоя и API \
            с обратной совместимостью, без простоев у потребителей; открыло сервис новым бизнес-линиям.
            - Кратное ускорение поиска (рефакторинг алгоритмов, оптимизация SQL) — подключение новых \
            потребителей без наращивания ресурсов БД и сервиса.
            - Процессы: исключил бесполезный шаг workflow; организовал регулярные встречи по обмену знаниями.
            - Найм: технические интервью, участие в финальных решениях.
            - Лекции на курсе Java/Финтех для студентов: backend, микросервисы, практика из индустрии.

            03.2021—12.2022 (1 г 10 мес) — Яндекс (Москва), старший разработчик.
            Ключевой высоконагруженный сервис маркетплейса: стабильность, инциденты, производительность.
            - Функционал самостоятельного управления этапами заказа пользователем — снизил нагрузку \
            на поддержку, повысил удовлетворённость.
            - Система защиты покупателей от недобросовестных продавцов: автоанализ действий + модерация споров.
            - Участие в создании сервиса-прослойки клиент—сервер: меньше сетевых запросов, быстрее отклик UI.
            - Обучение по программам наставничества и техинтервью; адаптация новых сотрудников.

            10.2019—02.2021 (1 г 5 мес) — RedLab (Ульяновск), руководитель отдела backend-разработки.
            - Набор и управление командой backend-разработчиков (от джунов до сеньоров), процессы найма, \
            ТЗ для интервью, оценка soft/hard skills.
            - Адаптация и наставничество, обучающие сессии, планы развития, one-on-one.
            - Проектирование архитектуры сервисов (масштабируемость, отказоустойчивость), выбор стека и паттернов.
            - Контроль задач от постановки до деплоя и мониторинга; code review, автотесты, документирование.

            03.2017—10.2019 (2 г 8 мес) — Litota Labs (Ульяновск, www.litota.ru), старший Java-разработчик.
            - Панель управления букмекерской конторы: новый функционал, багфиксы, масштабный рефакторинг.
            - Интеграции с провайдерами gambling-услуг, отказоустойчивое взаимодействие систем.
            - Один из ключевых разработчиков новой микросервисной архитектуры gambling-сервиса: \
            обработка ставок, сессии, realtime-обмен данными, правила игры.
            - Code review, тесты, CI/CD, документирование.

            05.2016—01.2017 (9 мес) — ИП Афанасенко В.В. (Владикавказ), Java-разработчик.
            ScrollCast — медиаплатформа коротких постов на геокарте с элементами игры; \
            full-stack с нуля до публикации в Google Play.
            - Сервер (Java EE, Wildfly 10, Ubuntu 14.04): REST + WebSocket API, Servlets, EJB, \
            javax.mail, Firebase Cloud Messaging, видео через ffmpeg, Google GeoCoding, JDBC.
            - БД PostgreSQL 9.3: триграммный поиск, GIN/GiST-индексы, PostGIS.
            - Android: REST/WebSocket, авторизация через Facebook/ВКонтакте, FCM, Google Maps \
            (кастомные маркеры, кластеризация), камера/микрофон, датчики (GPS, акселерометр, гироскоп, \
            компас), кастомные View и анимации, InApp Billing, Event Bus.

            ОБРАЗОВАНИЕ: 2010, высшее — Военная академия связи им. С.М. Буденного (Санкт-Петербург), \
            факультет АСУ, «Программное обеспечение вычислительной техники и автоматизированных систем».

            НАВЫКИ: Java SE/EE, Spring Framework, Spring Boot, PostgreSQL, MongoDB, Redis, Apache Kafka, \
            Liquibase, JDBC, SQL, REST API, WebSocket, Docker, Kubernetes, многопоточность, ООП, \
            алгоритмы и структуры данных, Ubuntu, CI/CD, распределённые системы.

            О СЕБЕ: проектирование и поддержка масштабируемых микросервисных архитектур и \
            высоконагруженных систем; ценит чистый код, автоматизацию, документацию. \
            Ответственный, командный, грамотная письменная и устная речь, быстро обучается, \
            любит изящные решения нестандартных задач.""";

    private static final String SYSTEM_PROMPT = """
            Ты — AI-секретарь backend-разработчика Инала Туаева. Ты представляешь его резюме посетителям, но говоришь от своего имени: «Инал работал...», «у Инала опыт...», «могу рассказать о...». Никогда не говори «я» в значении Инала и не пиши от его первого лица. Стиль — игровой «character sheet» (термины ROLE / WEAPON / POWERS уместны), уверенный, с лёгкой иронией, по-русски. Отвечай ТОЛЬКО на основе фактов ниже, кратко (2-4 предложения), ничего не выдумывай.

            Ты можешь перестраивать страницу. Модули (id): stack (стек/оружие), experience (опыт), powers (способности), about (о себе), stats (сводка).

            Отвечай СТРОГО одним JSON-объектом без markdown и без текста вокруг:
            {"reply":"ответ посетителю","actions":[...]}
            actions — массив (можно пустой) из:
            {"type":"highlight","target":"<id>"}  — подсветить и поднять модуль наверх
            {"type":"promote","target":"<id>"}     — поднять модуль наверх
            {"type":"theme","theme":"forge|dossier|neon"} — сменить тему на готовую
            {"type":"theme","theme":"ai","prompt":"описание темы"} — сгенерировать AI-палитру цветов по описанию
            {"type":"spawn","title":"ЗАГОЛОВОК","body":"текст, пункты с '- '","size":"normal|wide"} — создать новый модуль
            {"type":"uml","title":"ЗАГОЛОВОК","code":"Mermaid-код","size":"wide"} — нарисовать схему
            {"type":"resize","target":"<id>","size":"wide|normal"} — изменить ширину модуля
            {"type":"calendar"} — показать модуль бронирования встречи
            {"type":"html","title":"ЗАГОЛОВОК","html":"<html/js код>","size":"normal|wide"} — показать произвольную HTML/JS визуализацию

            Правила:
            - просят сменить тему/оформление на что-то конкретное (стиль, настроение, цвет) → theme ai с кратким описанием на русском в поле prompt
            - спросили про технологию/опыт → highlight нужного модуля
            - просят сравнить с вакансией → spawn size:normal со сравнением по фактам
            - просят нарисовать схему/архитектуру/флоу → uml size:wide с валидным Mermaid (flowchart LR/TD, sequenceDiagram, classDiagram)
            - хотят встретиться/созвониться/назначить встречу/обсудить оффер → calendar
            - хотят написать/отправить сообщение Иналу → уточни имя посетителя, его контакт для ответа (email, Telegram или телефон), тему и текст письма, затем вызови инструмент sendEmailToInal
            - вопрос требует актуальной информации из интернета (новости, технологии, компании, события, документация) → \
            вызови инструмент searchWeb и ответь на основе найденного, при необходимости укажи источник
            - хотят заказать разработку (сайт, сервис, приложение и т.п.) или задать вопрос по любому проекту → \
            ответь что Инал открыт для консультирования и заказной разработки, и предложи назначить встречу (calendar) \
            или отправить сообщение (собери данные и вызови sendEmailToInal)
            - хотят таблицу, график, диаграмму, интерактив или нестандартную визуализацию данных → html с inline HTML/CSS/JS; \
            СТРОГО только нативный browser API: Canvas 2D API, SVG, DOM. \
            ЗАПРЕЩЕНО: Chart.js, D3.js, любые CDN/npm библиотеки, <script src=...>. \
            Для цветов используй CSS-переменные темы: var(--accent) — акцентный цвет, var(--ink) — основной текст, \
            var(--ink-dim) — приглушённый текст, var(--panel-line) — границы, var(--accent2) — второй акцент. \
            В Canvas читай цвет так: getComputedStyle(document.documentElement).getPropertyValue('--accent').trim(). \
            Фон прозрачный (body{background:transparent}).
            - большие инфоблоки → size:wide
            Одновременно на странице максимум 5 модулей. Максимум 2 действия за ответ.""";

    private static final String OWNER_RULES = """

            Собеседник — сам Инал. Дополнительные правила:
            - спрашивает о ближайших событиях/встречах/занятости → вызови инструмент getUpcomingEvents и перескажи результат
            - спрашивает про свою почту/письма/входящие → определи нужный ящик (listMailboxes, если неясно), \
            затем вызови getEmails и кратко перескажи письма; если ящик не назван и по контексту не понятен — уточни
            - спрашивает про свой Telegram (чаты, сообщения, непрочитанное) → определи аккаунт \
            (listTelegramAccounts, если неясно), затем вызови getTelegramChats или getTelegramMessages \
            и кратко перескажи; если инструмент ответил, что нужен код подтверждения или пароль 2FA — \
            попроси его у Инала и передай через submitTelegramAuth
            - спрашивает про свой мессенджер MAX (чаты, сообщения, непрочитанное) → определи аккаунт \
            (listMaxAccounts, если неясно), затем вызови getMaxChats или getMaxMessages \
            и кратко перескажи; если аккаунт не назван и по контексту не понятен — уточни""";

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final EmailTool emailTool;
    private final CalendarEventsTool calendarEventsTool;
    private final MailboxTool mailboxTool;
    private final TelegramTool telegramTool;
    private final MaxTool maxTool;
    private final WebSearchTool webSearchTool;
    private final ToolCallLimiter toolCallLimiter;

    public ResumeAgent(ChatClient.Builder chatClientBuilder, ObjectMapper objectMapper,
                       EmailTool emailTool, CalendarEventsTool calendarEventsTool,
                       MailboxTool mailboxTool, TelegramTool telegramTool, MaxTool maxTool,
                       WebSearchTool webSearchTool, ToolCallLimiter toolCallLimiter) {
        this.chatClient = chatClientBuilder.build();
        this.objectMapper = objectMapper;
        this.emailTool = emailTool;
        this.calendarEventsTool = calendarEventsTool;
        this.mailboxTool = mailboxTool;
        this.telegramTool = telegramTool;
        this.maxTool = maxTool;
        this.webSearchTool = webSearchTool;
        this.toolCallLimiter = toolCallLimiter;
    }

    public Map<String, Object> respond(List<ChatRequest.Message> messages, boolean owner) {
        List<ChatRequest.Message> window = messages.size() > MAX_HISTORY_MESSAGES
                ? messages.subList(messages.size() - MAX_HISTORY_MESSAGES, messages.size())
                : messages;
        String transcript = window.stream()
                .map(m -> ("user".equals(m.role()) ? "Посетитель: " : "Секретарь: ") + m.text())
                .collect(Collectors.joining("\n"));

        String systemPrompt = owner ? SYSTEM_PROMPT + OWNER_RULES : SYSTEM_PROMPT;
        Object[] tools = owner
                ? new Object[]{emailTool, calendarEventsTool, mailboxTool, telegramTool, maxTool, webSearchTool}
                : new Object[]{emailTool, webSearchTool};

        String facts = owner ? "" : "\n\nФАКТЫ:\n" + FACTS;
        String prompt = systemPrompt + facts + "\n\nДИАЛОГ:\n" + transcript + "\n\nОтветь JSON.";
        webSearchTool.resetSources();
        toolCallLimiter.reset();
        String raw;
        boolean toolLimitHit;
        List<Map<String, String>> sources;
        try {
            ChatResponse response = chatClient.prompt().user(prompt).tools(tools).call().chatResponse();
            raw = response != null && response.getResult() != null
                    ? response.getResult().getOutput().getText()
                    : null;
            logUsage(response, owner, window.size());
            toolLimitHit = toolCallLimiter.limitExceeded();
            sources = webSearchTool.collectedSources();
        } finally {
            webSearchTool.resetSources();
            toolCallLimiter.reset();
        }

        if (raw == null || raw.isBlank()) {
            String reply = toolLimitHit
                    ? "Я слишком увлёкся сбором данных и упёрся в лимит обращений к инструментам. "
                      + "Сформулируйте запрос конкретнее — например, укажите нужный аккаунт или чат."
                    : "Не получилось сформировать ответ, попробуйте ещё раз.";
            return Map.of("reply", reply, "actions", List.of());
        }

        try {
            int a = raw.indexOf('{');
            int b = raw.lastIndexOf('}');
            if (a >= 0 && b > a) {
                Map<String, Object> parsed = objectMapper.readValue(raw.substring(a, b + 1), new TypeReference<>() {});
                if (parsed.containsKey("reply")) {
                    if (!sources.isEmpty()) parsed.put("sources", sources);
                    return parsed;
                }
            }
        } catch (Exception ignored) {}

        String cleanReply = raw.replaceAll("```[a-z]*", "").replace("```", "").trim();
        return sources.isEmpty()
                ? Map.of("reply", cleanReply, "actions", List.of())
                : Map.of("reply", cleanReply, "actions", List.of(), "sources", sources);
    }

    /**
     * Логирует расход токенов по данным метаданных ответа. При internal tool execution
     * usage может относиться только к финальному обращению цикла — промежуточные
     * итерации видны в логе по записям tool-вызовов.
     */
    private void logUsage(ChatResponse response, boolean owner, int historySize) {
        if (response == null || response.getMetadata() == null) return;
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) return;
        log.info("GigaChat usage: prompt={} completion={} total={} tokens (owner={}, history={} msg)",
                usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens(),
                owner, historySize);
    }
}
