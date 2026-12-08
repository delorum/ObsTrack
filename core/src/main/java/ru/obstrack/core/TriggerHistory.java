package ru.obstrack.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public final class TriggerHistory {
    private static final String HEADING = "Задачи триггера";
    private static final String META = " <!-- obstrack:occurrence ";
    private static final String END = " -->";
    private static final int LIMIT = 10;
    private static final Gson JSON = new Gson();
    private static final Comparator<Entry> NEWEST_FIRST = Comparator.comparing(Entry::created,
            OffsetDateTime.timeLineOrder()).reversed();

    public record Entry(UUID id, String title, OffsetDateTime created, LocalDate closedOn, Task.Status status) {
        static Entry from(Task task) {
            return new Entry(task.id(), task.title(), task.created(), task.closedOn(), task.status());
        }
    }

    private TriggerHistory() {}

    static List<Entry> latest(List<Entry> entries) {
        return entries.stream().sorted(NEWEST_FIRST).limit(LIMIT).toList();
    }

    static List<Entry> read(String markdown) {
        var entries = new ArrayList<Entry>();
        var ids = new HashSet<UUID>();
        for (String row : Markdown.list(markdown, HEADING)) {
            int boundary = row.indexOf("]]") + 2;
            if (boundary < 2 || !row.startsWith(META, boundary) || !row.endsWith(END))
                throw new IllegalArgumentException("Некорректная запись истории триггера");
            UUID id = Markdown.link(row.substring(0, boundary));
            var fields = JsonParser.parseString(row.substring(boundary + META.length(), row.length() - END.length()))
                    .getAsJsonObject();
            var status = Task.Status.stored(fields.get("status").getAsString());
            var closed = fields.has("closed_on") ? LocalDate.parse(fields.get("closed_on").getAsString()) : null;
            if (!ids.add(id) || (status == Task.Status.OPEN) != (closed == null))
                throw new IllegalArgumentException("Некорректная запись истории триггера: " + id);
            entries.add(new Entry(id, fields.get("title").getAsString(),
                    OffsetDateTime.parse(fields.get("created").getAsString()), closed, status));
        }
        return latest(entries);
    }

    static String write(List<Entry> entries) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        for (var entry : entries) {
            var fields = new JsonObject();
            fields.addProperty("title", entry.title());
            fields.addProperty("created", entry.created().toString());
            fields.addProperty("status", entry.status().name());
            if (entry.closedOn() != null) fields.addProperty("closed_on", entry.closedOn().toString());
            out.append("- ").append(Markdown.wiki(entry.id(), entry.title())).append(META)
                    .append(JSON.toJson(fields)).append(END).append('\n');
        }
        return out.toString();
    }
}
