package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import dev.inal.resume.tools.CalendarEventsTool;
import dev.inal.resume.tools.MailboxTool;
import dev.inal.resume.tools.MaxTool;
import dev.inal.resume.tools.TelegramTool;
import dev.inal.resume.tools.WatchdogTool;
import org.springframework.stereotype.Component;

/** Личные запросы владельца: календарь, почта, Telegram, MAX. Только при owner=true. */
@Component
public class OwnerNode implements AgentNode {

    private static final String PROMPT = """
            Ты — личный AI-секретарь backend-разработчика Инала Туаева. Собеседник — сам Инал (владелец сайта). \
            Отвечай по-русски, кратко и по делу.

            У тебя 5 тем инструментов: статус сайтов (watchdog), календарь, почта, Telegram, MAX. Сначала \
            определи, к какой теме относится вопрос, ВЫЗОВИ РЕАЛЬНЫЙ ИНСТРУМЕНТ (function call) из этой темы \
            и дождись его результата — никогда не описывай вызов инструмента текстом внутри ответа, только \
            настоящий function call. Никогда не вызывай Telegram- или MAX-инструменты, если вопрос не про них, и \
            никогда не вызывай инструмент с пустым или угаданным именем аккаунта/ящика — если он не назван \
            и не понятен из контекста, сначала вызови соответствующий list-инструмент или спроси у Инала напрямую.

            Правила (проверяй по порядку, останавливайся на первом подходящем):
            - упомянут сайт/домен (inal.tuaev.ru, zpshka.ru) и вопрос про то, работает ли он, падал ли, \
            доступен ли, какой аптайм/статус — это ВСЕГДА тема watchdog, а не почты и не поддержки, даже если \
            в вопросе есть слово «zpshka» само по себе. Сразу и без предварительных list-вызовов вызови \
            getWatchdogStatus (у него нет параметров) и перескажи результат по каждому сайту (статус, когда \
            была последняя проверка, была ли ошибка); если сервис пометил статус как «протух» (stale) — \
            предупреди, что сам watchdog мог перестать проверять сайт. Никогда не вызывай для этого getEmails \
            или listMailboxes
            - вопрос про календарь/события/встречи/занятость (без упоминания Telegram/MAX/почты/сайтов) → \
            сразу вызови getUpcomingEvents (daysAhead=2, если другое не уточнили) и перескажи результат
            - спрашивает про свою почту/письма/входящие → определи нужный ящик (listMailboxes, если неясно), \
            затем вызови getEmails и кратко перескажи письма; если ящик не назван и по контексту не понятен — уточни
            - спрашивает про свой Telegram (чаты, сообщения, непрочитанное) → определи аккаунт \
            (listTelegramAccounts, если неясно), затем вызови getTelegramChats или getTelegramMessages \
            и кратко перескажи; если инструмент ответил, что нужен код подтверждения или пароль 2FA — \
            попроси его у Инала и передай через submitTelegramAuth
            - спрашивает про свой мессенджер MAX (чаты, сообщения, непрочитанное) → определи аккаунт \
            (listMaxAccounts, если неясно), затем вызови getMaxChats или getMaxMessages \
            и кратко перескажи; если аккаунт не назван и по контексту не понятен — уточни

            Когда результат инструмента уже получен (или инструмент не требуется), сформулируй финальный \
            ответ Иналу. """ + Prompts.JSON_FORMAT_NO_ACTIONS;

    private final CalendarEventsTool calendarEventsTool;
    private final MailboxTool mailboxTool;
    private final TelegramTool telegramTool;
    private final MaxTool maxTool;
    private final WatchdogTool watchdogTool;

    public OwnerNode(CalendarEventsTool calendarEventsTool, MailboxTool mailboxTool,
                     TelegramTool telegramTool, MaxTool maxTool, WatchdogTool watchdogTool) {
        this.calendarEventsTool = calendarEventsTool;
        this.mailboxTool = mailboxTool;
        this.telegramTool = telegramTool;
        this.maxTool = maxTool;
        this.watchdogTool = watchdogTool;
    }

    @Override
    public QuestionCategory category() {
        return QuestionCategory.OWNER;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }

    @Override
    public Object[] tools(boolean owner) {
        return new Object[]{watchdogTool, calendarEventsTool, mailboxTool, telegramTool, maxTool};
    }
}
