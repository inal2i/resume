package dev.inal.resume.agents;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Разбор JSON-контракта {@code {"reply":…,"actions":[…]}} из ответов GigaChat.
 * Модель нестабильна в форматировании: может экранировать кавычки всего объекта,
 * перейти на одинарные кавычки, вложить JSON в reply или оборвать объект на
 * полуслове — поэтому парсер лояльный, с каскадом деградаций до регулярок.
 * Вынесен из {@link ResumeAgent}, чтобы оркестрация не смешивалась со спасением
 * битого синтаксиса.
 */
final class ModelJsonParser {

    private static final JsonMapper LENIENT_MAPPER = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .enable(JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES)
            .build();

    /** Последний рубеж: вытащить текст reply из синтаксически битого JSON. */
    private static final Pattern REPLY_PATTERN = Pattern.compile(
            "[\"']reply[\"']\\s*:\\s*[\"'](.*?)[\"']\\s*[,}]\\s*([\"']actions|$)",
            Pattern.DOTALL);

    /** Плоские action-объекты без вложенных фигурных скобок — так их можно вытащить регуляркой из мусора. */
    private static final Pattern ACTION_PATTERN = Pattern.compile(
            "\\{[^{}]*[\"']type[\"'][^{}]*\\}");

    /**
     * GigaChat иногда вместо настоящего function call (через tool-calling API) пишет
     * псевдо-вызов текстом прямо в ответе — {"function_call":{"name":...,"args":{...}}}.
     * Такой ответ не содержит "reply" и не парсится как обычный JSON-контракт узла.
     */
    private static final Pattern LEAKED_FUNCTION_CALL_PATTERN = Pattern.compile(
            "^\\s*\\{\\s*[\"']function_call[\"']", Pattern.DOTALL);

    private ModelJsonParser() {
    }

    static boolean isLeakedFunctionCall(String raw) {
        return raw != null && LEAKED_FUNCTION_CALL_PATTERN.matcher(raw).find();
    }

    /** true, если после salvage от reply остался только JSON-мусор ({, [, кавычки), а не читаемый текст. */
    static boolean isJsonPunctuationNoise(String reply) {
        return reply.isBlank() || reply.matches("[{}\\[\\],\\s\"']*");
    }

    /** Разбирает ответ модели, терпя экранированные кавычки и вложенный в reply JSON. */
    static Map<String, Object> parse(String raw) {
        return parse(raw, 0);
    }

    private static Map<String, Object> parse(String raw, int depth) {
        if (raw == null || depth > 2) return null;
        int a = raw.indexOf('{');
        int b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        String json = raw.substring(a, b + 1);
        for (String candidate : List.of(json, json.replace("\\\"", "\""))) {
            try {
                Map<String, Object> parsed = LENIENT_MAPPER.readValue(candidate, new TypeReference<Map<String, Object>>() {});
                if (!parsed.containsKey("reply")) continue;
                if (parsed.get("reply") instanceof String s && s.trim().startsWith("{") && s.contains("reply")) {
                    Map<String, Object> inner = parse(s, depth + 1);
                    if (inner != null) return inner;
                    // Вложенный reply похож на JSON, но структурно битый (двойное экранирование,
                    // несбалансированные скобки) — выручаем текст и действия регуляркой вместо
                    // того, чтобы показать посетителю сырой JSON-мусор.
                    Map<String, Object> result = salvage(s);
                    if (parsed.get("actions") instanceof List<?> outerActions && !outerActions.isEmpty()) {
                        result.put("actions", outerActions);
                    }
                    return result;
                }
                return parsed;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** Вытаскивает читаемый текст и action-объекты регуляркой из синтаксически битого JSON. */
    static Map<String, Object> salvage(String raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reply", salvageReply(raw));
        result.put("actions", salvageActions(raw));
        return result;
    }

    private static String salvageReply(String raw) {
        var matcher = REPLY_PATTERN.matcher(raw);
        String text = matcher.find() ? matcher.group(1) : stripReplyEnvelope(raw);
        text = unescapeQuotes(text)
                .replaceAll("[{\\[]\\s*[\"']?(actions|type)[\"']?.*$", "")
                .replaceAll("```[a-z]*", "")
                .replace("```", "")
                .trim();
        return text.isBlank() ? unescapeQuotes(raw).trim() : text;
    }

    /**
     * Последний рубеж перед тем, как озвучить/показать сырой JSON целиком: если
     * REPLY_PATTERN не смог найти границы reply (например, модель воткнула
     * незаэкранированную кавычку посреди текста и тем самым оборвала JSON-строку
     * раньше времени), хотя бы отрезаем очевидную обёртку {"reply":"…"} по краям —
     * то, что останется внутри, гораздо ближе к читаемому тексту, чем дословный
     * JSON со скобками и служебным ключом "reply", который иначе прочитает TTS.
     */
    private static String stripReplyEnvelope(String raw) {
        String s = raw.trim();
        s = s.replaceFirst("^\\{\\s*[\"']reply[\"']\\s*:\\s*[\"']", "");
        s = s.replaceFirst("[\"']?\\s*\\}\\s*$", "");
        return s;
    }

    private static List<Object> salvageActions(String raw) {
        List<Object> actions = new ArrayList<>();
        var matcher = ACTION_PATTERN.matcher(unescapeQuotes(raw));
        while (matcher.find()) {
            try {
                actions.add(LENIENT_MAPPER.readValue(matcher.group(), new TypeReference<Map<String, Object>>() {}));
            } catch (Exception ignored) {}
        }
        return actions;
    }

    private static String unescapeQuotes(String s) {
        return s.replaceAll("\\\\+\"", "\"");
    }
}
