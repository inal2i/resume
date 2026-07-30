package dev.inal.resume.api;

import dev.inal.resume.agents.ResumeAgent;
import dev.inal.resume.service.ThemeService;
import dev.inal.resume.service.YandexSttService;
import dev.inal.resume.service.YandexTtsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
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
    private final YandexTtsService yandexTtsService;

    @Value("${spring.ai.gigachat.chat.options.model}")
    private String modelName;

    public ChatController(ResumeAgent resumeAgent, ThemeService themeService, YandexSttService yandexSttService,
                           YandexTtsService yandexTtsService) {
        this.resumeAgent = resumeAgent;
        this.themeService = themeService;
        this.yandexSttService = yandexSttService;
        this.yandexTtsService = yandexTtsService;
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
        log.info("Client /api/chat request (owner={}, msgs={}): {}",
                owner, request.messages().size(), request.messages().get(request.messages().size() - 1).text());
        Map<String, Object> result = safeRespond(request.messages(), owner);
        log.info("Client /api/chat response: {}", result);
        return ResponseEntity.ok(result);
    }

    /**
     * Аудио на входе — сырой PCM 16-bit little-endian mono, ESP32S3 присылает уже
     * законченную голосовую фразу целиком. Ответ — синтезированная через Yandex
     * SpeechKit TTS речь в том же сыром PCM-формате (см. {@link #voiceResponse}),
     * чтобы устройство могло сразу проигрывать её через I2S без декодирования.
     */
    @PostMapping(value = "/voice")
    public ResponseEntity<?> voice(@RequestBody byte[] audio, Authentication authentication) {
        if (audio == null || audio.length == 0) {
            return ResponseEntity.badRequest().body("No audio provided");
        }
        log.info("Client /api/voice request: {} bytes audio", audio.length);
        String text;
        try {
            text = yandexSttService.recognize(audio);
        } catch (Exception e) {
            log.error("STT recognition failed: {}", e.getMessage(), e);
            return voiceResponse("Не удалось распознать голосовой запрос, попробуйте ещё раз.", "",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (text.isBlank()) {
            return voiceResponse("Не расслышал вопрос, повторите, пожалуйста.", "", HttpStatus.OK);
        }

        boolean owner = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        Map<String, Object> result = safeRespond(List.of(new ChatRequest.Message("user", text)), owner);
        Object replyValue = result.get("reply");
        String reply = replyValue == null ? "" : String.valueOf(replyValue);
        if (reply.isBlank()) {
            log.warn("Node produced a blank reply for voice request, using fallback text: {}", result);
            reply = "Не получилось сформировать ответ, попробуйте ещё раз.";
        }
        return voiceResponse(reply, text, HttpStatus.OK);
    }

    /**
     * Синтезирует {@code replyText} через {@link YandexTtsService} и отдаёт сырой
     * PCM (`Content-Type: application/octet-stream`, формат — в заголовке
     * `X-Audio-Format`). Если синтез недоступен (ключ не настроен, ошибка
     * Yandex TTS) — деградирует к прежнему текстовому JSON-контракту
     * (`{"reply": ..., "actions": []}`), чтобы устройство могло показать или
     * озвучить ответ своими средствами.
     */
    private ResponseEntity<?> voiceResponse(String replyText, String transcript, HttpStatus status) {
        byte[] speech;
        try {
            speech = yandexTtsService.synthesize(replyText);
        } catch (Exception e) {
            log.error("TTS synthesis failed: {}", e.getMessage(), e);
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("reply", replyText);
            fallback.put("actions", List.of());
            if (!transcript.isBlank()) fallback.put("transcript", transcript);
            log.info("Client /api/voice response (TTS fallback to text): {}", fallback);
            return ResponseEntity.status(status).body(fallback);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.add("X-Audio-Format", "pcm_s16le;rate=" + yandexTtsService.getSampleRateHertz() + ";channels=1");
        headers.add("X-Reply-Text", base64(replyText));
        headers.add("X-Transcript", base64(transcript));
        log.info("Client /api/voice response: {} bytes audio, reply=\"{}\"", speech.length, replyText);
        return new ResponseEntity<>(speech, headers, status);
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * GigaChat иногда присылает function_call с битыми/отсутствующими аргументами (например, ключ с лишним
     * пробелом), и Spring AI роняет это NullPointerException'ом при попытке распаковать null в примитивный
     * параметр tool-метода — такое долетало бы до клиента голым HTTP 500. AI-специфичные ошибки (рейт-лимит,
     * недоступность GigaChat) пробрасываем дальше — их обрабатывает {@link #handleAiError}.
     */
    private Map<String, Object> safeRespond(List<ChatRequest.Message> messages, boolean owner) {
        try {
            return resumeAgent.respond(messages, owner);
        } catch (NonTransientAiException | TransientAiException e) {
            throw e;
        } catch (Exception e) {
            log.error("Unexpected error while handling chat request: {}", e.getMessage(), e);
            return Map.of("reply", "Что-то пошло не так при обработке запроса, попробуйте переформулировать вопрос.",
                    "actions", List.of());
        }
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
        log.info("Client /api/theme request: {}", request.prompt());
        try {
            ThemePalette palette = themeService.generate(request.prompt());
            log.info("Client /api/theme response: {}", palette);
            return ResponseEntity.ok(palette);
        } catch (IllegalStateException e) {
            return ResponseEntity.unprocessableEntity().body(e.getMessage());
        }
    }
}
