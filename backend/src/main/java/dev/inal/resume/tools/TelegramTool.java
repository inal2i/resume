package dev.inal.resume.tools;

import dev.inal.resume.service.TelegramService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class TelegramTool {

    private static final Logger log = LoggerFactory.getLogger(TelegramTool.class);

    private static final int MAX_ITEMS = 15;

    private final TelegramService telegramService;

    public TelegramTool(TelegramService telegramService) {
        this.telegramService = telegramService;
    }

    @Tool(description = """
            Возвращает список Telegram-аккаунтов Инала: телефон, описание и статус авторизации \
            (READY — готов, WAIT_CODE — ждёт код подтверждения, WAIT_PASSWORD — ждёт пароль 2FA, \
            NOT_CONNECTED — подключится при первом обращении). \
            Вызывай, чтобы понять, какой аккаунт имеет в виду Инал, прежде чем читать чаты.
            """)
    public List<TelegramService.AccountInfo> listTelegramAccounts() {
        List<TelegramService.AccountInfo> accounts = telegramService.listAccounts();
        log.info("Telegram accounts tool call: {} account(s)", accounts.size());
        return accounts;
    }

    @Tool(description = """
            Возвращает последние диалоги (чаты) Telegram-аккаунта Инала, от свежих к старым: \
            название чата, число непрочитанных, последнее сообщение с отправителем и датой (МСК). \
            Если Инал не уточнил аккаунт, спроси или используй listTelegramAccounts.
            """)
    public Object getTelegramChats(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "true — только чаты с непрочитанными сообщениями") boolean unreadOnly,
            @ToolParam(description = "сколько чатов вернуть, от 1 до 15") int limit) {
        try {
            int capped = Math.max(1, Math.min(limit, MAX_ITEMS));
            List<TelegramService.ChatPreview> chats = telegramService.getChats(phone, unreadOnly, capped);
            log.info("Telegram chats tool call: phone='{}' unreadOnly={} -> {} chat(s)",
                    phone, unreadOnly, chats.size());
            return chats;
        } catch (Exception e) {
            log.error("Failed to fetch telegram chats for '{}': {}", phone, e.getMessage(), e);
            return Map.of("error", "Не удалось получить чаты: " + e.getMessage());
        }
    }

    @Tool(description = """
            Возвращает последние сообщения из конкретного чата Telegram-аккаунта Инала \
            (от новых к старым): отправитель, текст, дата (МСК), признаки непрочитанного \
            и исходящего сообщения.
            """)
    public Object getTelegramMessages(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "название чата или имя собеседника, как в списке чатов") String chat,
            @ToolParam(description = "сколько сообщений вернуть, от 1 до 15") int limit) {
        try {
            int capped = Math.max(1, Math.min(limit, MAX_ITEMS));
            List<TelegramService.MessagePreview> messages = telegramService.getMessages(phone, chat, capped);
            log.info("Telegram messages tool call: phone='{}' chat='{}' -> {} message(s)",
                    phone, chat, messages.size());
            return messages;
        } catch (Exception e) {
            log.error("Failed to fetch telegram messages for '{}' chat '{}': {}", phone, chat, e.getMessage(), e);
            return Map.of("error", "Не удалось получить сообщения: " + e.getMessage());
        }
    }

    @Tool(description = """
            Передаёт код подтверждения из Telegram или пароль двухфакторной аутентификации \
            для входа в аккаунт. Вызывай только когда аккаунт в статусе WAIT_CODE или \
            WAIT_PASSWORD и Инал прислал код/пароль в чате.
            """)
    public String submitTelegramAuth(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "код подтверждения или пароль 2FA от Инала") String value) {
        try {
            String status = telegramService.submitAuth(phone, value);
            log.info("Telegram auth tool call: phone='{}' -> {}", phone, status);
            return switch (status) {
                case "READY" -> "Авторизация успешна, аккаунт готов к работе";
                case "WAIT_PASSWORD" -> "Код принят, теперь нужен пароль двухфакторной аутентификации";
                case "WAIT_CODE" -> "Код не принят, Telegram запросил код заново";
                default -> "Статус аккаунта: " + status;
            };
        } catch (Exception e) {
            log.error("Failed to submit telegram auth for '{}': {}", phone, e.getMessage(), e);
            return "Ошибка: " + e.getMessage();
        }
    }
}
