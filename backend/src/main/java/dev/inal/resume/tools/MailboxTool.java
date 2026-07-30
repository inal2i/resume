package dev.inal.resume.tools;

import dev.inal.resume.service.MailboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class MailboxTool {

    private static final Logger log = LoggerFactory.getLogger(MailboxTool.class);

    private static final int MAX_EMAILS = 10;

    private final MailboxService mailboxService;

    public MailboxTool(MailboxService mailboxService) {
        this.mailboxService = mailboxService;
    }

    @Tool(description = """
            Список email-ящиков Инала: адрес и назначение. Вызывай перед чтением писем, \
            если непонятно, какой ящик имеется в виду.
            """)
    public List<MailboxService.MailboxInfo> listMailboxes() {
        List<MailboxService.MailboxInfo> mailboxes = mailboxService.listMailboxes();
        log.info("Mailbox list tool call: {} mailbox(es)", mailboxes.size());
        return mailboxes;
    }

    @Tool(description = """
            Входящие письма из ящика Инала, от новых к старым: отправитель, тема, дата (МСК), \
            непрочитанность, фрагмент текста. Ящик не ясен — спроси или вызови listMailboxes.
            """)
    public Object getEmails(
            @ToolParam(description = "адрес ящика, например inal4353@mail.ru") String mailbox,
            @ToolParam(description = "true — только непрочитанные", required = false) Boolean unreadOnly,
            @ToolParam(description = "число писем, 1–10", required = false) Integer limit) {
        try {
            boolean unread = Boolean.TRUE.equals(unreadOnly);
            int capped = Math.max(1, Math.min(limit == null ? MAX_EMAILS : limit, MAX_EMAILS));
            List<MailboxService.EmailPreview> emails = mailboxService.getEmails(mailbox, unread, capped);
            log.info("Mailbox emails tool call: mailbox='{}' unreadOnly={} -> {} email(s)",
                    mailbox, unread, emails.size());
            return emails;
        } catch (Exception e) {
            log.error("Failed to fetch emails from '{}': {}", mailbox, e.getMessage(), e);
            return Map.of("error", "Не удалось получить письма: " + e.getMessage());
        }
    }
}
