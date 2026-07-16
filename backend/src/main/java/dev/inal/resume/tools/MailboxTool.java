package dev.inal.resume.tools;

import dev.inal.resume.service.MailboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class MailboxTool {

    private static final Logger log = LoggerFactory.getLogger(MailboxTool.class);

    private static final int MAX_EMAILS = 10;

    private final MailboxService mailboxService;

    public MailboxTool(MailboxService mailboxService) {
        this.mailboxService = mailboxService;
    }

    @Tool(description = """
            Возвращает список email-ящиков Инала: адрес и краткое описание назначения. \
            Вызывай, чтобы понять, какой ящик имеет в виду Инал, прежде чем читать письма.
            """)
    public List<MailboxService.MailboxInfo> listMailboxes() {
        List<MailboxService.MailboxInfo> mailboxes = mailboxService.listMailboxes();
        log.info("Mailbox list tool call: {} mailbox(es)", mailboxes.size());
        return mailboxes;
    }

    @Tool(description = """
            Возвращает письма из указанного email-ящика Инала (входящие, от новых к старым). \
            Для каждого письма: отправитель, тема, дата (МСК), признак непрочитанности \
            и фрагмент текста. Если Инал не уточнил ящик, спроси или используй listMailboxes.
            """)
    public List<MailboxService.EmailPreview> getEmails(
            @ToolParam(description = "адрес ящика, например inal4353@mail.ru") String mailbox,
            @ToolParam(description = "true — только непрочитанные письма, false — все подряд") boolean unreadOnly,
            @ToolParam(description = "сколько писем вернуть, от 1 до 10") int limit) {
        try {
            int capped = Math.max(1, Math.min(limit, MAX_EMAILS));
            List<MailboxService.EmailPreview> emails = mailboxService.getEmails(mailbox, unreadOnly, capped);
            log.info("Mailbox emails tool call: mailbox='{}' unreadOnly={} -> {} email(s)",
                    mailbox, unreadOnly, emails.size());
            return emails;
        } catch (Exception e) {
            log.error("Failed to fetch emails from '{}': {}", mailbox, e.getMessage(), e);
            throw new IllegalStateException("Не удалось получить письма: " + e.getMessage());
        }
    }
}
