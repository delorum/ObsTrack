package ru.obstrack.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ClosedIndex {
    static final String HEADING = "Завершенные";
    private static final String METADATA = " <!-- obstrack: ";
    static final int RECENT_PER_TRIGGER = 5;
    private static final Gson JSON = new Gson();

    record Entry(UUID id, String title, Task.Status status, LocalDate date, UUID trigger, LocalDate due,
                 String location, OffsetDateTime changed) {
        static Entry from(Task task) {
            return task == null || task.status() == Task.Status.OPEN ? null
                    : new Entry(task.id(), task.title(), task.status(), task.closedOn(), task.trigger(), task.due(),
                            task.location(), task.trigger() == null ? null : task.statusChanged());
        }

        boolean matches(Task task) {
            var current = from(task);
            if (current == null || changed != null) return equals(current);
            return equals(new Entry(current.id, current.title, current.status, current.date, current.trigger,
                    current.due, current.location, null));
        }

        boolean countsAsCompletion() { return status == Task.Status.DONE || status == Task.Status.CANCELLED; }
    }

    record Partition(Map<UUID, Entry> recent, Map<UUID, Map<UUID, Entry>> older) {}

    private ClosedIndex() {}

    private static List<Entry> ordered(Map<UUID, Entry> entries) {
        var ordered = new ArrayList<>(entries.values());
        ordered.sort(Comparator.comparing(Entry::date).reversed()
                .thenComparing(Entry::changed, Comparator.nullsLast(OffsetDateTime.timeLineOrder().reversed()))
                .thenComparing(Entry::id));
        return ordered;
    }

    static Partition partition(Map<UUID, Entry> entries) {
        var recent = new LinkedHashMap<UUID, Entry>();
        var older = new LinkedHashMap<UUID, Map<UUID, Entry>>();
        var counts = new HashMap<UUID, Integer>();
        for (Entry entry : ordered(entries)) {
            if (entry.trigger == null || counts.merge(entry.trigger, 1, Integer::sum) <= RECENT_PER_TRIGGER) {
                recent.put(entry.id, entry);
            } else {
                older.computeIfAbsent(entry.trigger, id -> new LinkedHashMap<>()).put(entry.id, entry);
            }
        }
        return new Partition(recent, older);
    }

    static String write(Map<UUID, Entry> entries) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        for (Entry entry : ordered(entries)) {
            var metadata = new JsonObject();
            metadata.addProperty("title", entry.title());
            metadata.addProperty("status", entry.status().name());
            metadata.addProperty("closed_on", entry.date().toString());
            if (entry.trigger() != null) metadata.addProperty("trigger", entry.trigger().toString());
            if (entry.changed() != null) metadata.addProperty("status_changed", entry.changed().toString());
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
            var changed = fields.has("status_changed")
                    ? OffsetDateTime.parse(fields.get("status_changed").getAsString()) : null;
            if (status == Task.Status.OPEN || !wiki.equals(Markdown.wiki(id, title))
                    || result.putIfAbsent(id, new Entry(id, title, status, date, trigger, due, location, changed)) != null)
                throw new IllegalArgumentException("Некорректная запись о завершённой задаче: " + id);
        }
        return result;
    }
}
