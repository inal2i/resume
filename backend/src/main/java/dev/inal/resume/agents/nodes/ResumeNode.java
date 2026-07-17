package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import org.springframework.stereotype.Component;

/** Вопросы про опыт, навыки и карьеру Инала. Полные FACTS, без инструментов. */
@Component
public class ResumeNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            Отвечай ТОЛЬКО на основе фактов ниже.

            """ + Prompts.JSON_FORMAT + """

            actions — массив (можно пустой) из:
            {"type":"highlight","target":"<id>"} — подсветить и поднять модуль наверх
            {"type":"promote","target":"<id>"} — поднять модуль наверх
            {"type":"spawn","title":"ЗАГОЛОВОК","body":"текст, пункты с '- '","size":"normal|wide"} — создать новый модуль
            """ + Prompts.MODULES + """

            Правила:
            - спросили про технологию/опыт → highlight нужного модуля
            - просят сравнить с вакансией → spawn size:normal со сравнением по фактам
            """ + Prompts.LIMITS + "\n\nФАКТЫ:\n" + Prompts.FACTS;

    @Override
    public QuestionCategory category() {
        return QuestionCategory.RESUME;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }
}
