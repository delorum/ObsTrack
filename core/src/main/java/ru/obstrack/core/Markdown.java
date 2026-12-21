package ru.obstrack.core;

import static java.util.stream.Collectors.toList;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Markdown {
    private static final Gson JSON = new Gson();
    private static final Pattern WIKI = Pattern.compile("^\\[\\[(" + Paths.TASKS
            + "/[0-9a-f]{2}/([0-9a-f-]{36}))\\|[^\\]\\r\\n]+]]$");
    private static final Pattern INDEX_LINK = Pattern.compile("(?m)^- (.+)$");
    private static final String DETAILS = "<!-- obstrack:details -->";
    private static final String MOTIVATION = "<!-- obstrack:motivation -->";
    private static final String COMMENTS = "<!-- obstrack:comments -->";
    private static final String NEWEST_COMMENTS = "<!-- obstrack:comments-newest-first -->";
    private static final String COMMENT = "<!-- obstrack:comment ";
    private static final String ESCAPE = "<!-- obstrack:literal -->";

    private Markdown() {}

    static String task(Task task, Function<UUID, String> title) {
        var meta = new LinkedHashMap<String, Object>();
        meta.put("title", task.title());
        meta.put("status", task.status().name());
        meta.put("created", task.created().toString());
        meta.put("status_changed", task.statusChanged().toString());
        put(meta, "closed_on", task.closedOn());
        put(meta, "due", task.due());
        meta.put("index_on_close", task.indexOnClose());
        if (!task.location().isEmpty()) meta.put("location", task.location());
        put(meta, "trigger", task.trigger());
        for (var relation : Task.Relation.values()) {
            if (!task.linked(relation).isEmpty())
                meta.put(relation.key, task.linked(relation).stream().map(id -> wiki(id, title.apply(id))).collect(toList()));
        }
        var body = new StringBuilder();
        section(body, DETAILS, "Подробности", task.details());
        section(body, MOTIVATION, "Зачем", task.motivation());
        section(body, COMMENTS, "Комментарии", "");
        if (!task.comments().isEmpty()) body.append(NEWEST_COMMENTS).append('\n');
        for (var comment : task.comments()) {
            body.append(COMMENT).append(comment.id()).append(' ').append(comment.date())
                    .append(' ').append(comment.statusChange()).append(" -->\n")
                    .append("### ").append(comment.date().toLocalDate()).append(" · ")
                    .append(comment.date().toLocalTime().withSecond(0).withNano(0)).append("\n\n")
                    .append(escape(comment.text())).append("\n\n");
        }
        return document(meta, body.toString());
    }

    static Task task(UUID id, String input) {
        Document doc = read(input);
        var links = new HashMap<Task.Relation, List<UUID>>();
        for (var relation : Task.Relation.values()) {
            if (doc.meta.containsKey(relation.key)) {
                var ids = new ArrayList<UUID>();
                for (JsonElement item : doc.meta.get(relation.key).getAsJsonArray())
                    ids.add(link(item.getAsString()));
                links.put(relation, ids);
            }
        }
        int details = doc.body.indexOf(DETAILS + "\n");
        int motivation = doc.body.indexOf("\n" + MOTIVATION + "\n");
        int comments = doc.body.indexOf("\n" + COMMENTS + "\n");
        if (details != 0 || motivation <= details || comments <= motivation)
            throw new IllegalArgumentException("Ожидаются разделы задачи ObsTrack");
        String history = doc.body.substring(comments + 1);
        var entries = new ArrayList<Task.Comment>();
        int from = history.indexOf("\n" + COMMENT);
        boolean newestFirst = from >= 0 && history.substring(0, from).contains(NEWEST_COMMENTS);
        while (from >= 0) {
            int lineEnd = history.indexOf('\n', from + 1);
            String line = history.substring(from + 1, lineEnd);
            if (!line.endsWith(" -->")) throw new IllegalArgumentException("Некорректный комментарий");
            String[] fields = line.substring(COMMENT.length(), line.length() - 4).split(" ");
            if (fields.length != 3 || !(fields[2].equals("true") || fields[2].equals("false")))
                throw new IllegalArgumentException("Некорректные поля комментария");
            int next = history.indexOf("\n" + COMMENT, lineEnd);
            entries.add(new Task.Comment(UUID.fromString(fields[0]), OffsetDateTime.parse(fields[1]),
                    content(history.substring(lineEnd + 1, next < 0 ? history.length() : next + 1)),
                    Boolean.parseBoolean(fields[2])));
            from = next;
        }
        // Earlier notes append new entries, so reverse them before sorting equal timestamps.
        if (!newestFirst) Collections.reverse(entries);
        return new Task(id, doc.required("title"), content(doc.body.substring(DETAILS.length() + 1, motivation + 1)),
                content(doc.body.substring(motivation + MOTIVATION.length() + 2, comments + 1)),
                Task.Status.stored(doc.required("status")), OffsetDateTime.parse(doc.required("created")),
                OffsetDateTime.parse(doc.required("status_changed")), doc.optional("closed_on", LocalDate::parse),
                doc.optional("due", LocalDate::parse), !Boolean.FALSE.equals(doc.optional("index_on_close", Boolean::valueOf)),
                doc.optional("location", String::toString), doc.optional("trigger", UUID::fromString), entries, links);
    }

    static String trigger(Trigger trigger) {
        var meta = new LinkedHashMap<String, Object>();
        meta.put("title", trigger.title());
        if (!trigger.location().isEmpty()) meta.put("location", trigger.location());
        meta.put("mode", trigger.mode().name());
        meta.put("unit", trigger.unit().name());
        meta.put("interval", trigger.interval());
        put(meta, "start", trigger.start());
        if (trigger.deadlineDays() != null) meta.put("deadline_days", trigger.deadlineDays());
        var body = new StringBuilder();
        if (!trigger.details().isEmpty() || !trigger.motivation().isEmpty()) {
            section(body, DETAILS, "Подробности", trigger.details());
            section(body, MOTIVATION, "Зачем", trigger.motivation());
        }
        return document(meta, body.toString());
    }

    static Trigger trigger(UUID id, String input) {
        Document doc = read(input);
        String details = "";
        String motivation = "";
        if (doc.body.startsWith(DETAILS + "\n")) {
            int boundary = doc.body.indexOf("\n" + MOTIVATION + "\n");
            if (boundary < 0) throw new IllegalArgumentException("Ожидается раздел «Зачем»");
            details = content(doc.body.substring(DETAILS.length() + 1, boundary + 1));
            motivation = content(doc.body.substring(boundary + MOTIVATION.length() + 2));
        }
        return new Trigger(id, doc.required("title"), doc.optional("location", String::toString),
                Trigger.Mode.valueOf(doc.required("mode")), Trigger.Unit.valueOf(doc.required("unit")),
                Integer.parseInt(doc.required("interval")), LocalDate.parse(doc.required("start")),
                doc.optional("deadline_days", Integer::parseInt),
                details, motivation);
    }

    static String index(String heading, List<UUID> ids, Function<UUID, String> title) {
        var out = new StringBuilder("# ").append(heading).append("\n\n");
        ids.forEach(id -> out.append("- ").append(wiki(id, title.apply(id))).append('\n'));
        return out.toString();
    }

    static List<UUID> index(String input, String heading) {
        var lines = list(input, heading);
        return lines.stream().map(Markdown::link).collect(toList());
    }

    static String refreshIndexAliases(String input, Function<UUID, String> title) {
        return refreshIndexRows(input, old -> {
            UUID id = link(old);
            return wiki(id, title.apply(id));
        });
    }

    static String refreshIndexRows(String input, UnaryOperator<String> refresh) {
        Matcher entries = INDEX_LINK.matcher(input);
        var output = new StringBuffer();
        while (entries.find()) {
            String old = entries.group(1);
            String current = refresh.apply(old);
            if (!old.equals(current))
                entries.appendReplacement(output, Matcher.quoteReplacement("- " + current));
        }
        if (output.length() == 0) return input;
        return entries.appendTail(output).toString();
    }

    static String locations(List<String> values) {
        var out = new StringBuilder("# Местоположения\n\n");
        values.forEach(value -> out.append("- ").append(value).append('\n'));
        return out.toString();
    }

    static List<String> locations(String input) {
        return list(input, "Местоположения").stream()
                .filter(value -> !value.equals(Task.NO_LOCATION_LABEL)).toList();
    }

    static List<String> list(String input, String heading) {
        var lines = input.lines().filter(line -> !line.isBlank()).collect(toList());
        if (lines.isEmpty() || !lines.get(0).equals("# " + heading))
            throw new IllegalArgumentException("Ожидается заголовок «" + heading + "»");
        var result = new ArrayList<String>();
        for (String line : lines.subList(1, lines.size())) {
            if (!line.startsWith("- ") || line.substring(2).isBlank())
                throw new IllegalArgumentException("Некорректная строка списка: " + line);
            result.add(line.substring(2));
        }
        if (result.stream().distinct().count() != result.size())
            throw new IllegalArgumentException("Повторяющаяся строка списка");
        return List.copyOf(result);
    }

    static UUID link(String text) {
        var match = WIKI.matcher(text);
        if (!match.matches()) throw new IllegalArgumentException("Некорректная ссылка: " + text);
        UUID id = UUID.fromString(match.group(2));
        if (!match.group(1).equals(Paths.TASKS + "/" + id.toString().substring(0, 2) + "/" + id))
            throw new IllegalArgumentException("Некорректный путь ссылки: " + text);
        return id;
    }

    static String wiki(UUID id, String title) {
        String path = Paths.task(id);
        String alias = title.replace('|', '¦').replace('[', '［').replace(']', '］');
        return "[[" + path.substring(0, path.length() - 3) + "|" + alias + "]]";
    }

    private static void put(Map<String, Object> meta, String key, Object value) {
        if (value != null) meta.put(key, value.toString());
    }

    private static String document(Map<String, Object> meta, String body) {
        var result = new StringBuilder("---\n");
        meta.forEach((key, value) -> result.append(key).append(": ").append(JSON.toJson(value)).append('\n'));
        return result.append("---\n").append(body).toString();
    }

    private static Document read(String input) {
        input = input.replace("\r\n", "\n");
        int end = input.indexOf("\n---\n", 4);
        if (!input.startsWith("---\n") || end < 0) throw new IllegalArgumentException("Нет YAML-свойств");
        var meta = new HashMap<String, JsonElement>();
        for (String line : input.substring(4, end).split("\n")) {
            int colon = line.indexOf(':');
            String key = colon < 1 ? "" : line.substring(0, colon);
            if (key.isEmpty() || meta.putIfAbsent(key, propertyValue(key, line.substring(colon + 1).strip())) != null)
                throw new IllegalArgumentException("Некорректное свойство: " + line);
        }
        return new Document(meta, input.substring(end + 5));
    }

    private static JsonElement propertyValue(String key, String value) {
        try {
            return JsonParser.parseString(value);
        } catch (JsonSyntaxException error) {
            boolean plainScalar = switch (key) {
                case "title", "location", "created", "status_changed", "closed_on", "due", "start" -> true;
                default -> false;
            };
            if (!plainScalar || value.startsWith("\"") || value.startsWith("'")
                    || value.startsWith("[") || value.startsWith("{")) throw error;
            // Obsidian can write titles and timestamps as unquoted YAML values.
            return new JsonPrimitive(value);
        }
    }

    private static String escape(String text) {
        return java.util.Arrays.stream(text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1))
                .map(line -> line.startsWith("<!-- obstrack:") ? ESCAPE + line : line)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String content(String section) {
        int newline = section.indexOf("\n\n");
        if (newline < 0 || !section.startsWith("#")) throw new IllegalArgumentException("Нет заголовка раздела");
        String text = section.substring(newline + 2);
        if (text.endsWith("\n\n")) text = text.substring(0, text.length() - 2);
        else if (text.endsWith("\n")) text = text.substring(0, text.length() - 1);
        return java.util.Arrays.stream(text.split("\n", -1))
                .map(line -> line.startsWith(ESCAPE) ? line.substring(ESCAPE.length()) : line)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static void section(StringBuilder out, String marker, String heading, String body) {
        out.append(marker).append("\n## ").append(heading).append("\n\n").append(escape(body)).append("\n\n");
    }

    private record Document(Map<String, JsonElement> meta, String body) {
        String required(String key) {
            if (!meta.containsKey(key)) throw new IllegalArgumentException("Не задано свойство " + key);
            return meta.get(key).getAsString();
        }
        <T> T optional(String key, Function<String, T> parse) {
            return meta.containsKey(key) ? parse.apply(required(key)) : null;
        }
    }
}
