package dev.inal.resume.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.mailboxes")
public record MailboxProperties(List<Mailbox> list) {

    public record Mailbox(String address, String description,
                          String host, int port,
                          String username, String password) {

        public boolean configured() {
            return host != null && !host.isBlank()
                    && password != null && !password.isBlank();
        }
    }

    public List<Mailbox> list() {
        return list != null ? list : List.of();
    }
}
