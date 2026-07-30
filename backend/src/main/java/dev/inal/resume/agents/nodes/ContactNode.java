package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import dev.inal.resume.tools.CalendarBusyTool;
import dev.inal.resume.tools.EmailTool;
import org.springframework.stereotype.Component;

/** Встречи, офферы, сообщения Иналу, заказ разработки. Инструменты — email и занятость календаря. */
@Component
public class ContactNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            """ + Prompts.JSON_FORMAT + """

            actions — массив (можно пустой) из:
            {"type":"calendar"} — показать модуль бронирования встречи

            getBusyPeriods и sendEmailToInal — это РЕАЛЬНЫЕ ИНСТРУМЕНТЫ (function call), а не actions: \
            когда они нужны, ВЫЗОВИ ИХ по-настоящему и дождись результата, никогда не пиши их имя внутри \
            JSON-ответа (ни в reply, ни в actions) — в actions допустим только {"type":"calendar"}.

            Правила:
            - хотят встретиться/созвониться/назначить встречу/обсудить оффер → calendar
            - спрашивают про занятость/свободное время Инала (когда свободен, занят ли, есть ли окна) \
            → вызови инструмент getBusyPeriods, перескажи занятые интервалы на ближайшие 2 рабочих дня (без деталей встреч — \
            их и не будет в ответе инструмента) и предложи забронировать свободное время (calendar)
            - хотят написать/отправить сообщение Иналу → уточни имя посетителя, его контакт для ответа (email, Telegram или телефон), тему и текст письма, затем вызови инструмент sendEmailToInal
            - хотят заказать разработку (сайт, сервис, приложение и т.п.) или консультацию → \
            ответь что Инал открыт для консультирования и заказной разработки, и предложи назначить встречу (calendar) \
            или отправить сообщение (собери данные и вызови sendEmailToInal)
            Максимум 2 действия за ответ.""";

    private final EmailTool emailTool;
    private final CalendarBusyTool calendarBusyTool;

    public ContactNode(EmailTool emailTool, CalendarBusyTool calendarBusyTool) {
        this.emailTool = emailTool;
        this.calendarBusyTool = calendarBusyTool;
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
        return new Object[]{emailTool, calendarBusyTool};
    }
}
