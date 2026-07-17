package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import dev.inal.resume.tools.WebSearchTool;
import org.springframework.stereotype.Component;

/** Вопросы, требующие актуальной информации из интернета. Инструмент — поиск. */
@Component
public class WebSearchNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            """ + Prompts.JSON_FORMAT_NO_ACTIONS + """

            Вопрос требует актуальной информации из интернета (новости, технологии, компании, события, документация) → \
            вызови инструмент searchWeb и ответь на основе найденного, при необходимости укажи источник.""";

    private final WebSearchTool webSearchTool;

    public WebSearchNode(WebSearchTool webSearchTool) {
        this.webSearchTool = webSearchTool;
    }

    @Override
    public QuestionCategory category() {
        return QuestionCategory.WEB;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }

    @Override
    public Object[] tools(boolean owner) {
        return new Object[]{webSearchTool};
    }
}
