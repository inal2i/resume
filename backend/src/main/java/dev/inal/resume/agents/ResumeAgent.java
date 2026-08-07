package dev.inal.resume.agents;

import dev.inal.resume.api.ChatRequest;
import dev.inal.resume.config.ToolCallLimiter;
import dev.inal.resume.tools.WebSearchTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Оркестратор мультиагентной системы: роутер (GigaChat Lite) выбирает категорию,
 * дальше запрос обрабатывает специализированный {@link AgentNode} со своим узким
 * промптом и своим набором инструментов. Так каждый запрос платит только за то,
 * что реально нужно его сценарию, вместо монолитного промпта со всеми правилами
 * и схемами всех 29 tool-методов.
 * <p>
 * Разбор JSON-ответов модели (включая спасение битого синтаксиса) — в
 * {@link ModelJsonParser}.
 */
@Component
public class ResumeAgent {

    private static final Logger log = LoggerFactory.getLogger(ResumeAgent.class);

    /**
     * Сколько последних сообщений диалога отправлять в GigaChat. Каждое обращение
     * оплачивается целиком (системный промпт + факты + история), поэтому без окна
     * стоимость длинного диалога растёт квадратично.
     */
    private static final int MAX_HISTORY_MESSAGES = 10;

    private final ChatClient chatClient;
    private final RouterAgent routerAgent;
    private final Map<QuestionCategory, AgentNode> nodes;
    private final WebSearchTool webSearchTool;
    private final ToolCallLimiter toolCallLimiter;
    private final ResponseTool responseTool;

    public ResumeAgent(ChatClient.Builder chatClientBuilder,
                       RouterAgent routerAgent, List<AgentNode> nodeList,
                       WebSearchTool webSearchTool, ToolCallLimiter toolCallLimiter,
                       ResponseTool responseTool) {
        this.chatClient = chatClientBuilder.build();
        this.routerAgent = routerAgent;
        this.nodes = nodeList.stream().collect(Collectors.toMap(
                AgentNode::category, n -> n,
                (a, b) -> a, () -> new EnumMap<>(QuestionCategory.class)));
        this.webSearchTool = webSearchTool;
        this.toolCallLimiter = toolCallLimiter;
        this.responseTool = responseTool;
    }

    public Map<String, Object> respond(List<ChatRequest.Message> messages, boolean owner) {
        List<ChatRequest.Message> window = messages.size() > MAX_HISTORY_MESSAGES
                ? messages.subList(messages.size() - MAX_HISTORY_MESSAGES, messages.size())
                : messages;
        String transcript = window.stream()
                .map(m -> ("user".equals(m.role()) ? "Посетитель: " : "Секретарь: ") + m.text())
                .collect(Collectors.joining("\n"));

        QuestionCategory category = routerAgent.classify(window, owner);
        AgentNode node = nodes.get(category);
        if (node == null) {
            log.warn("No node registered for category {}, fallback to RESUME", category);
            node = nodes.get(QuestionCategory.RESUME);
        }
        log.info("Node {} handles request (category={}, owner={}, history={} msg)",
                node.getClass().getSimpleName(), category, owner, window.size());

        String prompt = node.systemPrompt(owner) + "\n\nДИАЛОГ:\n" + transcript + "\n\nОтветь JSON.";
        Object[] nodeTools = node.tools(owner);
        Object[] tools = new Object[nodeTools.length + 1];
        System.arraycopy(nodeTools, 0, tools, 0, nodeTools.length);
        tools[nodeTools.length] = responseTool;

        CallResult result = callModel(node, prompt, tools, transcript, category, owner, window.size());
        if (result.respondedVia() == null && ModelJsonParser.isLeakedFunctionCall(result.raw())) {
            log.warn("Node {} leaked function_call as plain text instead of a real tool call, retrying once: {}",
                    node.getClass().getSimpleName(), result.raw());
            String retryPrompt = prompt + "\n\nВ прошлый раз ты написал вызов функции текстом вместо того, чтобы "
                    + "по-настоящему вызвать инструмент (tool call) — так нельзя. Сейчас вызови нужный инструмент "
                    + "по-настоящему и не пиши в ответе JSON с полем function_call.";
            result = callModel(node, retryPrompt, tools, transcript, category, owner, window.size());
        }
        // Отдельный ретрай на "respond() вызван, но JSON в answer оборван" сюда специально не добавлен:
        // это воспроизводится детерминированно (тот же обрубленный JSON что в первый раз), а не флакует —
        // повтор тратит ещё один полный цикл tool-вызовов впустую и рискует упереться в таймаут прокси
        // без какого-либо шанса на успех. Такой случай сразу уходит в salvage()/graceful-деградацию ниже.
        List<Map<String, String>> sources = result.sources();
        boolean viaTool = result.respondedVia() != null;
        String raw = viaTool ? result.respondedVia() : result.raw();
        boolean toolLimitHit = result.toolLimitHit();
        log.info("Node {} response ({}): {}", node.getClass().getSimpleName(),
                viaTool ? "via respond() tool call" : "raw text", raw);

        if (raw == null || raw.isBlank()) {
            String reply = toolLimitHit
                    ? "Я слишком увлёкся сбором данных и упёрся в лимит обращений к инструментам. "
                      + "Сформулируйте запрос конкретнее — например, укажите нужный аккаунт или чат."
                    : "Не получилось сформировать ответ, попробуйте ещё раз.";
            return Map.of("reply", reply, "actions", List.of());
        }

        Map<String, Object> parsed = ModelJsonParser.parse(raw);
        if (parsed != null) {
            parsed.putIfAbsent("actions", List.of());
            if (!sources.isEmpty()) parsed.put("sources", sources);
            return parsed;
        }

        if (ModelJsonParser.isLeakedFunctionCall(raw)) {
            log.warn("Node {} answer is still a leaked function_call after retry, apologizing instead of reading it aloud: {}",
                    node.getClass().getSimpleName(), raw);
            return Map.of("reply", "Не получилось вызвать инструмент для этого запроса, попробуйте переформулировать вопрос.",
                    "actions", List.of());
        }

        log.warn("Model answer not parseable as JSON, salvaging reply text: {}", raw);
        Map<String, Object> salvaged = ModelJsonParser.salvage(raw);
        if (ModelJsonParser.isJsonPunctuationNoise(String.valueOf(salvaged.get("reply")))) {
            log.warn("Node {} salvaged reply is just JSON punctuation noise (likely a truncated respond() call "
                    + "even after retry), apologizing instead: {}", node.getClass().getSimpleName(), raw);
            salvaged.put("reply", "Не получилось сформировать ответ, попробуйте ещё раз или переформулируйте вопрос.");
        }
        if (!sources.isEmpty()) salvaged.put("sources", sources);
        return salvaged;
    }

    private record CallResult(String raw, boolean toolLimitHit, List<Map<String, String>> sources,
                              String respondedVia) {}

    /**
     * Пер-запросное состояние инструментов живёт в ThreadLocal трёх бинов —
     * это работает, пока tool-цикл Spring AI выполняется синхронно в потоке
     * HTTP-запроса. Сбрасываем всё одним методом до и после каждого обращения.
     */
    private void resetRequestState() {
        webSearchTool.resetSources();
        toolCallLimiter.reset();
        responseTool.reset();
    }

    private CallResult callModel(AgentNode node, String prompt, Object[] tools, String transcript,
                                 QuestionCategory category, boolean owner, int historySize) {
        resetRequestState();
        log.info("Node {} request: {}", node.getClass().getSimpleName(), transcript);
        long start = System.currentTimeMillis();
        try {
            ChatResponse response = chatClient.prompt().user(prompt).tools(tools).call().chatResponse();
            String raw = response != null && response.getResult() != null
                    ? response.getResult().getOutput().getText()
                    : null;
            logUsage(response, category, owner, historySize, System.currentTimeMillis() - start);
            return new CallResult(raw, toolCallLimiter.limitExceeded(), webSearchTool.collectedSources(),
                    responseTool.captured());
        } finally {
            resetRequestState();
        }
    }

    /**
     * Логирует расход токенов по данным метаданных ответа. При internal tool execution
     * usage может относиться только к финальному обращению цикла — промежуточные
     * итерации видны в логе по записям tool-вызовов.
     */
    private void logUsage(ChatResponse response, QuestionCategory category, boolean owner,
                          int historySize, long tookMs) {
        if (response == null || response.getMetadata() == null) return;
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) return;
        log.info("GigaChat usage: prompt={} completion={} total={} tokens (category={}, owner={}, history={} msg, took={} ms)",
                usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens(),
                category, owner, historySize, tookMs);
    }
}
