package dev.inal.resume.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    /**
     * Без заголовка Authorization просто отвечает {"owner": false} — обычный анонимный
     * посетитель. Неверные Basic-креды до этого метода не доходят: их отклоняет
     * {@link dev.inal.resume.config.LoggingBasicAuthenticationEntryPoint} (401 + лог).
     */
    @GetMapping(value = "/whoami", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> whoami(Authentication authentication) {
        boolean owner = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        if (owner) log.info("Успешный вход владельца: user={}", authentication.getName());
        return ResponseEntity.ok(Map.of("owner", owner));
    }
}
