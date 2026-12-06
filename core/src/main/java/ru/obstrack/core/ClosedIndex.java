package ru.obstrack.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class ClosedIndex {
    static final String HEADING = "Завершенные";
    private static final String METADATA = " <!-- obstrack: ";
    private static final Gson JSON = new Gson();

    record Entry(UUID id, String title, Task.Status status, LocalDate date, UUID trigger, LocalDate due, String location) {
        static Entry from(Task task) {
            return task == null || task.status() == Task.Status.OPEN ? null
                    : new Entry(task.id(), task.title(), task.status(), task.closedOn(), task.trigger(), task.due(), task.location());
        }
    }

    private ClosedIndex() {}

    static String write(Map<UUID, Entry> entries) {
        var ordered = new ArrayList<>(entries.values());
        ordered.sort(Comparator.comparing(Entry::date).reversed().thenComparing(Entry::id));
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        for (Entry entry : ordered) {
            var metadata = new JsonObject();
            metadata.addProperty("title", entry.title());
            metadata.addProperty("status", entry.status().name());
            metadata.addProperty("closed_on", entry.date().toString());
            if (entry.trigger() != null) metadata.addProperty("trigger", entry.trigger().toString());
            if (entry.due() != null) metadata.addProperty("due", entry.due().toString());
            if (!entry.location().equals(Task.ANYWHERE)) metadata.addProperty("location", entry.location());
            out.append("- ").append(Markdown.wiki(entry.id(), entry.title())).append(METADATA)
                    .append(JSON.toJson(metadata)).append(" -->\n");
        }
        return out.toString();
    }

    static Map<UUID, Entry> read(String markdown) {
        var result = new LinkedHashMap<UUID, Entry>();
        for (String line : Markdown.list(markdown, HEADING)) {
            int boundary = line.lastIndexOf(METADATA);
            if (boundary < 0 || !line.endsWith(" -->"))
                throw new IllegalArgumentException("Отсутствуют данные завершённой задачи");
            String wiki = line.substring(0, boundary);
            UUID id = Markdown.link(wiki);
            var fields = JsonParser.parseString(line.substring(boundary + METADATA.length(), line.length() - 4))
                    .getAsJsonObject();
            String title = fields.get("title").getAsString();
            Task.Status status = Task.Status.valueOf(fields.get("status").getAsString());
            LocalDate date = LocalDate.parse(fields.get("closed_on").getAsString());
            UUID trigger = fields.has("trigger") ? UUID.fromString(fields.get("trigger").getAsString()) : null;
            LocalDate due = fields.has("due") ? LocalDate.parse(fields.get("due").getAsString()) : null;
            String location = fields.has("location") ? fields.get("location").getAsString() : Task.ANYWHERE;
            if (status == Task.Status.OPEN || !wiki.equals(Markdown.wiki(id, title))
                    || result.putIfAbsent(id, new Entry(id, title, status, date, trigger, due, location)) != null)
                throw new IllegalArgumentException("Некорректная запись о завершённой задаче: " + id);
        }
        return result;
    }
}
