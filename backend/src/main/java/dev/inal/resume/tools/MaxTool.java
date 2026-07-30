package dev.inal.resume.tools;

import dev.inal.resume.service.MaxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class MaxTool {

    private static final Logger log = LoggerFactory.getLogger(MaxTool.class);

    private static final int MAX_ITEMS = 15;

    private final MaxService maxService;

    public MaxTool(MaxService maxService) {
        this.maxService = maxService;
    }

    @Tool(description = """
            Список аккаунтов мессенджера MAX Инала: телефон и назначение. Вызывай перед \
            чтением чатов, если непонятно, какой аккаунт имеется в виду.
            """)
    public List<MaxService.AccountInfo> listMaxAccounts() {
        List<MaxService.AccountInfo> accounts = maxService.listAccounts();
        log.info("MAX accounts tool call: {} account(s)", accounts.size());
        return accounts;
    }

    @Tool(description = """
            Последние чаты аккаунта MAX Инала, от свежих к старым: название, число непрочитанных, \
            последнее сообщение с отправителем и датой (МСК). Аккаунт не ясен — спроси \
            или вызови listMaxAccounts.
            """)
    public Object getMaxChats(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "true — только чаты с непрочитанными", required = false) Boolean unreadOnly,
            @ToolParam(description = "число чатов, 1–15", required = false) Integer limit) {
        try {
            boolean unread = Boolean.TRUE.equals(unreadOnly);
            int capped = Math.max(1, Math.min(limit == null ? MAX_ITEMS : limit, MAX_ITEMS));
            List<MaxService.ChatPreview> chats = maxService.getChats(phone, unread, capped);
            log.info("MAX chats tool call: phone='{}' unreadOnly={} -> {} chat(s)",
                    phone, unread, chats.size());
            return chats;
        } catch (Exception e) {
            log.error("Failed to fetch MAX chats for '{}': {}", phone, e.getMessage(), e);
            return Map.of("error", "Не удалось получить чаты MAX: " + e.getMessage());
        }
    }

    @Tool(description = """
            Последние сообщения чата аккаунта MAX Инала, от новых к старым: отправитель, \
            текст, дата (МСК), признаки непрочитанного и исходящего.
            """)
    public Object getMaxMessages(
            @ToolParam(description = "телефон аккаунта, например +79188207802") String phone,
            @ToolParam(description = "название чата или имя собеседника, как в списке чатов") String chat,
            @ToolParam(description = "число сообщений, 1–15", required = false) Integer limit) {
        try {
            int capped = Math.max(1, Math.min(limit == null ? MAX_ITEMS : limit, MAX_ITEMS));
            List<MaxService.MessagePreview> messages = maxService.getMessages(phone, chat, capped);
            log.info("MAX messages tool call: phone='{}' chat='{}' -> {} message(s)",
                    phone, chat, messages.size());
            return messages;
        } catch (Exception e) {
            log.error("Failed to fetch MAX messages for '{}' chat '{}': {}", phone, chat, e.getMessage(), e);
            return Map.of("error", "Не удалось получить сообщения MAX: " + e.getMessage());
        }
    }
}
