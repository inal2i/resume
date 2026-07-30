package dev.inal.resume.agents;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Единый реестр action-объектов, которые умеет применить фронтенд
 * ({@code useStore.js applyActionsAndCapture}). Узлы собирают из этого набора
 * только те действия, что им реально нужны, вместо копипасты одинаковых строк
 * промпта по файлам — так текст в промпте не может незаметно разъехаться с тем,
 * что фронтенд на самом деле умеет обработать.
 */
public enum Action {

    HIGHLIGHT("""
            {"type":"highlight","target":"<id>"} — подсветить и поднять модуль наверх"""),
    PROMOTE("""
            {"type":"promote","target":"<id>"} — поднять модуль наверх"""),
    THEME_PRESET("""
            {"type":"theme","theme":"forge|dossier|neon"} — сменить тему на готовую"""),
    THEME_AI("""
            {"type":"theme","theme":"ai","prompt":"описание темы"} — сгенерировать AI-палитру цветов по описанию"""),
    SPAWN("""
            {"type":"spawn","title":"ЗАГОЛОВОК","body":"текст, пункты с '- '","size":"normal|wide"} — создать новый модуль"""),
    UML("""
            {"type":"uml","title":"ЗАГОЛОВОК","code":"Mermaid-код","size":"wide"} — нарисовать схему"""),
    RESIZE("""
            {"type":"resize","target":"<id>","size":"wide|normal"} — изменить ширину модуля"""),
    HTML("""
            {"type":"html","title":"ЗАГОЛОВОК","html":"<html/js код>","size":"normal|wide"} — показать произвольную HTML/JS визуализацию"""),
    CALENDAR("""
            {"type":"calendar"} — показать модуль бронирования встречи""");

    private final String promptLine;

    Action(String promptLine) {
        this.promptLine = promptLine;
    }

    /** Собирает блок "actions — массив (можно пустой) из: ..." для промпта узла. */
    public static String promptBlock(Action... actions) {
        return "actions — массив (можно пустой) из:\n" + Arrays.stream(actions)
                .map(a -> a.promptLine)
                .collect(Collectors.joining("\n"));
    }
}
