package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import org.springframework.stereotype.Component;

/** Приветствия, благодарности и болтовня. Самый дешёвый узел: ни фактов, ни инструментов. */
@Component
public class SmalltalkNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            """ + Prompts.JSON_FORMAT_NO_ACTIONS + """

            Поддержи разговор и подскажи, что ты умеешь: рассказать про опыт и стек Инала, \
            сменить тему оформления, нарисовать схему или график, сравнить резюме с вакансией, \
            назначить встречу с Иналом или передать ему сообщение.""";

    @Override
    public QuestionCategory category() {
        return QuestionCategory.SMALLTALK;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }
}
