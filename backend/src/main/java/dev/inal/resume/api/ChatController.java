package dev.inal.resume.api;

import dev.inal.resume.agents.ResumeAgent;
import dev.inal.resume.service.ThemeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ResumeAgent resumeAgent;
    private final ThemeService themeService;

    @Value("${spring.ai.gigachat.chat.options.model}")
    private String modelName;

    public ChatController(ResumeAgent resumeAgent, ThemeService themeService) {
        this.resumeAgent = resumeAgent;
        this.themeService = themeService;
    }

    @GetMapping(value = "/info", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> info() {
        return ResponseEntity.ok(Map.of("model", modelName));
    }

    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> chat(@RequestBody ChatRequest request, Authentication authentication) {
        if (request.messages() == null || request.messages().isEmpty()) {
            return ResponseEntity.badRequest().body("No messages provided");
        }
        boolean owner = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        return ResponseEntity.ok(resumeAgent.respond(request.messages(), owner));
    }

    @ExceptionHandler({NonTransientAiException.class, TransientAiException.class})
    public ResponseEntity<?> handleAiError(RuntimeException e) {
        boolean rateLimited = e.getMessage() != null && e.getMessage().contains("429");
        log.error("AI backend error{}: {}", rateLimited ? " (rate limit)" : "", e.getMessage());
        String reply = rateLimited
                ? "Лимит запросов к GigaChat исчерпан — слишком много обращений подряд. "
                  + "Подождите минуту и повторите вопрос."
                : "AI-сервис сейчас недоступен, попробуйте чуть позже.";
        return ResponseEntity.status(rateLimited ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("reply", reply, "actions", List.of()));
    }

    @PostMapping(value = "/theme", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> generateTheme(@RequestBody ThemeRequest request) {
        if (request.prompt() == null || request.prompt().isBlank()) {
            return ResponseEntity.badRequest().body("No prompt provided");
        }
        try {
            return ResponseEntity.ok(themeService.generate(request.prompt()));
        } catch (IllegalStateException e) {
            return ResponseEntity.unprocessableEntity().body(e.getMessage());
        }
    }
}
