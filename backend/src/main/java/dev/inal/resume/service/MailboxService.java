package dev.inal.resume.service;

import dev.inal.resume.config.MailboxProperties;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.search.FlagTerm;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

@Service
public class MailboxService {

    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final int SNIPPET_LENGTH = 300;

    private final MailboxProperties properties;

    public MailboxService(MailboxProperties properties) {
        this.properties = properties;
    }

    public record MailboxInfo(String address, String description) {}

    public record EmailPreview(String from, String subject, String date, boolean unread, String snippet) {}

    private List<MailboxProperties.Mailbox> configuredMailboxes() {
        return properties.list().stream()
                .filter(MailboxProperties.Mailbox::configured)
                .toList();
    }

    public List<MailboxInfo> listMailboxes() {
        return configuredMailboxes().stream()
                .map(m -> new MailboxInfo(m.address(), m.description()))
                .toList();
    }

    public List<EmailPreview> getEmails(String address, boolean unreadOnly, int limit) throws Exception {
        MailboxProperties.Mailbox mailbox = configuredMailboxes().stream()
                .filter(m -> m.address().equalsIgnoreCase(address.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Неизвестный ящик: " + address
                        + ". Доступные: " + configuredMailboxes().stream()
                        .map(MailboxProperties.Mailbox::address).toList()));

        Properties props = new Properties();
        props.put("mail.store.protocol", "imaps");
        props.put("mail.imaps.connectiontimeout", "10000");
        props.put("mail.imaps.timeout", "15000");
        Session session = Session.getInstance(props);

        try (Store store = session.getStore("imaps")) {
            store.connect(mailbox.host(), mailbox.port(), mailbox.username(), mailbox.password());
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            try {
                Message[] messages = unreadOnly
                        ? inbox.search(new FlagTerm(new Flags(Flags.Flag.SEEN), false))
                        : lastMessages(inbox, limit);

                List<EmailPreview> result = new ArrayList<>();
                for (int i = messages.length - 1; i >= 0 && result.size() < limit; i--) {
                    result.add(toPreview(messages[i]));
                }
                return result;
            } finally {
                inbox.close(false);
            }
        }
    }

    private Message[] lastMessages(Folder inbox, int limit) throws Exception {
        int total = inbox.getMessageCount();
        if (total == 0) return new Message[0];
        int from = Math.max(1, total - limit + 1);
        return inbox.getMessages(from, total);
    }

    private EmailPreview toPreview(Message message) {
        String from = "";
        String subject = "";
        String date = "";
        boolean unread = false;
        String snippet = "";
        try {
            if (message.getFrom() != null && message.getFrom().length > 0) {
                InternetAddress addr = (InternetAddress) message.getFrom()[0];
                from = addr.getPersonal() != null
                        ? addr.getPersonal() + " <" + addr.getAddress() + ">"
                        : addr.getAddress();
            }
            subject = message.getSubject() != null ? message.getSubject() : "(без темы)";
            if (message.getSentDate() != null) {
                date = message.getSentDate().toInstant().atZone(MSK).format(FMT);
            }
            unread = !message.isSet(Flags.Flag.SEEN);
            snippet = extractText(message);
        } catch (Exception ignored) {}
        return new EmailPreview(from, subject, date, unread, snippet);
    }

    private String extractText(Part part) throws Exception {
        if (part.isMimeType("text/plain")) {
            return trim(String.valueOf(part.getContent()));
        }
        if (part.isMimeType("text/html")) {
            return trim(String.valueOf(part.getContent()).replaceAll("<[^>]+>", " "));
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            String html = "";
            for (int i = 0; i < multipart.getCount(); i++) {
                Part inner = multipart.getBodyPart(i);
                if (inner.isMimeType("text/plain")) return extractText(inner);
                if (inner.isMimeType("text/html")) html = extractText(inner);
                if (inner.isMimeType("multipart/*")) {
                    String nested = extractText(inner);
                    if (!nested.isBlank()) return nested;
                }
            }
            return html;
        }
        return "";
    }

    private String trim(String text) {
        String clean = text.replaceAll("[\\s\\u00A0]+", " ").trim();
        return clean.length() > SNIPPET_LENGTH ? clean.substring(0, SNIPPET_LENGTH) + "…" : clean;
    }
}
