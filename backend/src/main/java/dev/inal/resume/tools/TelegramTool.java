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
            Список Telegram-аккаунтов Инала: телефон, назначение и статус авторизации \
            (READY — готов, WAIT_CODE — ждёт код, WAIT_PASSWORD — ждёт пароль 2FA, \
            NOT_CONNECTED — подключится при первом обращении). Вызывай перед чтением чатов, \
            если непонятно, какой аккаунт имеется в виду.
            """)
    public List<TelegramService.AccountInfo> listTelegramAccounts() {
        List<TelegramService.AccountInfo> accounts = telegramService.listAccounts();
        log.info("Telegram accounts tool call: {} account(s)", accounts.size());
        return accounts;
    }

    @Tool(description = """
            Последние чаты Telegram-аккаунта Инала, от свежих к старым: название, число \
            непрочитанных, последнее сообщение с отправителем и датой (МСК). Аккаунт не ясен — \
            спроси или вызови listTelegramAccounts.
            """)
    public Object getTelegramChats(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "true — только чаты с непрочитанными", required = false) Boolean unreadOnly,
            @ToolParam(description = "число чатов, 1–15", required = false) Integer limit) {
        try {
            boolean unread = Boolean.TRUE.equals(unreadOnly);
            int capped = Math.max(1, Math.min(limit == null ? MAX_ITEMS : limit, MAX_ITEMS));
            List<TelegramService.ChatPreview> chats = telegramService.getChats(phone, unread, capped);
            log.info("Telegram chats tool call: phone='{}' unreadOnly={} -> {} chat(s)",
                    phone, unread, chats.size());
            return chats;
        } catch (Exception e) {
            log.error("Failed to fetch telegram chats for '{}': {}", phone, e.getMessage(), e);
            return Map.of("error", "Не удалось получить чаты: " + e.getMessage());
        }
    }

    @Tool(description = """
            Последние сообщения чата Telegram-аккаунта Инала, от новых к старым: отправитель, \
            текст, дата (МСК), признаки непрочитанного и исходящего.
            """)
    public Object getTelegramMessages(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "название чата или имя собеседника, как в списке чатов") String chat,
            @ToolParam(description = "число сообщений, 1–15", required = false) Integer limit) {
        try {
            int capped = Math.max(1, Math.min(limit == null ? MAX_ITEMS : limit, MAX_ITEMS));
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
            Передать код подтверждения Telegram или пароль 2FA для входа в аккаунт. \
            Только при статусе WAIT_CODE/WAIT_PASSWORD, когда Инал прислал код/пароль.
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
