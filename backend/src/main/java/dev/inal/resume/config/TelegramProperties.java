package dev.inal.resume.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.telegram")
public record TelegramProperties(String sessionDir, List<Account> accounts) {

    public record Account(String phone, String description, String apiId, String apiHash) {

        public boolean configured() {
            return apiId != null && !apiId.isBlank()
                    && apiHash != null && !apiHash.isBlank();
        }
    }

    public List<Account> accounts() {
        return accounts != null ? accounts : List.of();
    }
}
