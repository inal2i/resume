package dev.inal.resume.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.max")
public record MaxProperties(List<Account> accounts) {

    public record Account(String phone, String description, String token) {

        public boolean configured() {
            return token != null && !token.isBlank();
        }
    }

    public List<Account> accounts() {
        return accounts != null ? accounts : List.of();
    }
}
