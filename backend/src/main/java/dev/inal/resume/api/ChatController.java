package dev.inal.resume.api;

import dev.inal.resume.agents.ResumeAgent;
import dev.inal.resume.service.ThemeService;
import dev.inal.resume.service.YandexSttService;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ResumeAgent resumeAgent;
    private final ThemeService themeService;
    private final YandexSttService yandexSttService;

    @Value("${spring.ai.gigachat.chat.options.model}")
    private String modelName;

    public ChatController(ResumeAgent resumeAgent, ThemeService themeService, YandexSttService yandexSttService) {
        this.resumeAgent = resumeAgent;
        this.themeService = themeService;
        this.yandexSttService = yandexSttService;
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

    /** Аудио — сырой PCM 16-bit little-endian mono, ESP32S3 присылает уже законченную голосовую фразу целиком. */
    @PostMapping(value = "/voice", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> voice(@RequestBody byte[] audio, Authentication authentication) {
        if (audio == null || audio.length == 0) {
            return ResponseEntity.badRequest().body("No audio provided");
        }
        String text;
        try {
            text = yandexSttService.recognize(audio);
        } catch (Exception e) {
            log.error("STT recognition failed: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("reply", "Не удалось распознать голосовой запрос, попробуйте ещё раз.", "actions", List.of()));
        }
        if (text.isBlank()) {
            return ResponseEntity.ok(Map.of("reply", "Не расслышал вопрос, повторите, пожалуйста.", "actions", List.of()));
        }

        boolean owner = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        Map<String, Object> result = new LinkedHashMap<>(
                resumeAgent.respond(List.of(new ChatRequest.Message("user", text)), owner));
        result.put("transcript", text);
        return ResponseEntity.ok(result);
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
