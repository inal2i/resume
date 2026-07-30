package dev.inal.resume.agents;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/**
 * Финальный ответ узла посетителю — настоящий tool call вместо того, чтобы модель
 * молча дописывала JSON в свободный текст ответа. {@code returnDirect = true}
 * останавливает tool-цикл сразу после вызова — без этого модель получила бы
 * результат обратно и сделала бы ещё один оборот ради текста, который не нужен.
 * <p>
 * Единственный параметр {@code answer} — это тот же JSON-конверт
 * {@code {"reply":...,"actions":[...]}}, что раньше писался прямо в ответ, но
 * сериализованный в строку: разбить его на два отдельных tool-параметра
 * (reply/actions) на практике оказалось нельзя — GigaChat при заполнении двух
 * строковых function-аргументов одновременно обрывает оба на полуслове
 * (finish_reason=function_call, но arguments вида {"reply":"{","actions":"[..."}).
 * Один параметр с готовым JSON-текстом даёт GigaChat генерировать содержимое так
 * же, как раньше в свободном тексте (это стабильно работало), просто доставляет
 * его через гарантированный tool call вместо неоднозначного свободного текста.
 * Разбирает эту строку тот же {@code parseModelJson}/{@code salvage} в
 * {@link ResumeAgent}, что раньше разбирал свободный текст ответа.
 */
@Component
public class ResponseTool {

    private static final ThreadLocal<String> CAPTURED = new ThreadLocal<>();

    /** Сбросить перед обработкой нового запроса (и в finally после него). */
    public void reset() {
        CAPTURED.remove();
    }

    /** JSON-текст последнего вызова respond() в рамках текущего запроса, если он был. */
    public String captured() {
        return CAPTURED.get();
    }

    @Tool(description = """
            Ответ посетителю страницы. Это ЕДИНСТВЕННЫЙ способ дать финальный ответ — \
            когда готов ответить, вызови эту функцию по-настоящему (function call), \
            а не пиши JSON текстом в обычном ответе.
            answer — строка с ОДНИМ JSON-объектом: {"reply":"ответ посетителю","actions":[...]}. \
            Только двойные кавычки, без markdown вокруг.
            """, returnDirect = true)
    public String respond(String answer) {
        CAPTURED.set(answer);
        return "ok";
    }
}
