package dev.inal.resume.agents.nodes;

import dev.inal.resume.agents.AgentNode;
import dev.inal.resume.agents.Prompts;
import dev.inal.resume.agents.QuestionCategory;
import org.springframework.stereotype.Component;

/**
 * Управление страницей: темы, Mermaid-схемы, HTML-визуализации, модули.
 * Вместо полного FACTS — краткая выжимка карьеры для схем и графиков по опыту.
 */
@Component
public class PageNode implements AgentNode {

    private static final String PROMPT = Prompts.PERSONA + """

            Ты можешь перестраивать страницу. """ + Prompts.MODULES + """

            """ + Prompts.JSON_FORMAT + """

            actions — массив (можно пустой) из:
            {"type":"highlight","target":"<id>"} — подсветить и поднять модуль наверх
            {"type":"promote","target":"<id>"} — поднять модуль наверх
            {"type":"theme","theme":"forge|dossier|neon"} — сменить тему на готовую
            {"type":"theme","theme":"ai","prompt":"описание темы"} — сгенерировать AI-палитру цветов по описанию
            {"type":"spawn","title":"ЗАГОЛОВОК","body":"текст, пункты с '- '","size":"normal|wide"} — создать новый модуль
            {"type":"uml","title":"ЗАГОЛОВОК","code":"Mermaid-код","size":"wide"} — нарисовать схему
            {"type":"resize","target":"<id>","size":"wide|normal"} — изменить ширину модуля
            {"type":"html","title":"ЗАГОЛОВОК","html":"<html/js код>","size":"normal|wide"} — показать произвольную HTML/JS визуализацию

            Правила:
            - просят сменить тему/оформление на что-то конкретное (стиль, настроение, цвет) → theme ai с кратким описанием на русском в поле prompt
            - просят нарисовать схему/архитектуру/флоу → uml size:wide с валидным Mermaid (flowchart LR/TD, sequenceDiagram, classDiagram)
            - хотят таблицу, график, диаграмму, интерактив или нестандартную визуализацию данных → html с inline HTML/CSS/JS; \
            СТРОГО только нативный browser API: Canvas 2D API, SVG, DOM. \
            ЗАПРЕЩЕНО: Chart.js, D3.js, любые CDN/npm библиотеки, <script src=...>. \
            Для цветов используй CSS-переменные темы: var(--accent) — акцентный цвет, var(--ink) — основной текст, \
            var(--ink-dim) — приглушённый текст, var(--panel-line) — границы, var(--accent2) — второй акцент. \
            В Canvas читай цвет так: getComputedStyle(document.documentElement).getPropertyValue('--accent').trim(). \
            Фон прозрачный (body{background:transparent}).
            - большие инфоблоки → size:wide
            """ + Prompts.LIMITS + "\n\n" + Prompts.FACTS_BRIEF;

    @Override
    public QuestionCategory category() {
        return QuestionCategory.PAGE;
    }

    @Override
    public String systemPrompt(boolean owner) {
        return PROMPT;
    }
}
