package dev.inal.resume.agents;

/**
 * Специализированный узел мультиагентной системы. Каждый узел несёт узкий
 * системный промпт и только те инструменты, которые нужны его сценарию, —
 * так в GigaChat не уходят схемы всех tool-методов на каждый запрос.
 */
public interface AgentNode {

    Object[] NO_TOOLS = new Object[0];

    /** Категория роутера, которую обрабатывает узел. */
    QuestionCategory category();

    String systemPrompt(boolean owner);

    default Object[] tools(boolean owner) {
        return NO_TOOLS;
    }
}
