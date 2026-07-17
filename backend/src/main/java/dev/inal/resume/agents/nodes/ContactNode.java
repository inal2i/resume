package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import dev.inal.resume.tools.EmailTool;
import org.springframework.stereotype.Component;

/** Встречи, офферы, сообщения Иналу, заказ разработки. Инструмент — только email. */
@Component
public class ContactNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            """ + Prompts.JSON_FORMAT + """

            actions — массив (можно пустой) из:
            {"type":"calendar"} — показать модуль бронирования встречи

            Правила:
            - хотят встретиться/созвониться/назначить встречу/обсудить оффер → calendar
            - хотят написать/отправить сообщение Иналу → уточни имя посетителя, его контакт для ответа (email, Telegram или телефон), тему и текст письма, затем вызови инструмент sendEmailToInal
            - хотят заказать разработку (сайт, сервис, приложение и т.п.) или консультацию → \
            ответь что Инал открыт для консультирования и заказной разработки, и предложи назначить встречу (calendar) \
            или отправить сообщение (собери данные и вызови sendEmailToInal)
            Максимум 2 действия за ответ.""";

    private final EmailTool emailTool;

    public ContactNode(EmailTool emailTool) {
        this.emailTool = emailTool;
    }

    @Override
    public QuestionCategory category() {
        return QuestionCategory.CONTACT;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }

    @Override
    public Object[] tools(boolean owner) {
        return new Object[]{emailTool};
    }
}
