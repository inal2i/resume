package dev.inal.resume.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolExecutionEligibilityPredicate;
import org.springframework.stereotype.Component;

/**
 * Ограничивает число итераций tool-вызовов в рамках одного запроса к /api/chat.
 * Каждая итерация — отдельное обращение к GigaChat, поэтому без лимита зациклившаяся
 * модель быстро исчерпывает rate limit API (HTTP 429).
 * Подхватывается автоконфигурацией GigaChat как единственный бин
 * {@link ToolExecutionEligibilityPredicate}; счётчик живёт в ThreadLocal —
 * tool-цикл выполняется синхронно в потоке HTTP-запроса.
 */
@Component
public class ToolCallLimiter implements ToolExecutionEligibilityPredicate {

    private static final Logger log = LoggerFactory.getLogger(ToolCallLimiter.class);

    /**
     * Каждая итерация пересылает в GigaChat весь контекст заново (промпт + факты +
     * история + предыдущие tool-результаты), поэтому лимит держим минимальным:
     * трёх итераций хватает на цепочку «список аккаунтов → список чатов → сообщения».
     */
    public static final int MAX_TOOL_ITERATIONS = 3;

    private final ThreadLocal<Integer> iterations = ThreadLocal.withInitial(() -> 0);

    /** Сбросить счётчик перед обработкой нового запроса (и в finally после него). */
    public void reset() {
        iterations.remove();
    }

    /** true, если последний ответ модели оборван из-за превышения лимита. */
    public boolean limitExceeded() {
        return iterations.get() > MAX_TOOL_ITERATIONS;
    }

    @Override
    public boolean test(ChatOptions options, ChatResponse response) {
        boolean required = ToolCallingChatOptions.isInternalToolExecutionEnabled(options)
                && response != null && response.hasToolCalls();
        if (!required) return false;
        int used = iterations.get() + 1;
        iterations.set(used);
        if (used > MAX_TOOL_ITERATIONS) {
            log.warn("Tool call limit of {} exceeded, stopping tool loop", MAX_TOOL_ITERATIONS);
            return false;
        }
        return true;
    }
}
