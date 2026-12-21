package ru.obstrack.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ResultsIndex {
    static final String HEADING = "Итоги";
    private static final String STATUS = " <!-- obstrack:status ";
    private static final String RESULT = " <!-- obstrack:result ";
    private static final String END = " -->";
    private static final Gson JSON = new Gson();

    record Entry(UUID id, String wiki, String title, Task.Status status, LocalDate due, String location) {
        static Entry from(Task task) {
            return new Entry(task.id(), Markdown.wiki(task.id(), task.title()), task.title(), task.status(),
                    task.due(), task.location());
        }

        Entry withWiki(String value) { return new Entry(id, value, title, status, due, location); }

        Entry refreshAlias() { return withWiki(Markdown.wiki(id, title)); }

        boolean legacy() { return title == null; }
    }

    private ResultsIndex() {}

    static Map<UUID, Entry> read(String markdown) {
        var entries = new LinkedHashMap<UUID, Entry>();
        for (String line : Markdown.list(markdown, HEADING)) {
            String wiki = wiki(line);
            UUID id = Markdown.link(wiki);
            String suffix = line.substring(wiki.length());
            Entry entry;
            if (suffix.isEmpty()) {
                entry = new Entry(id, wiki, null, null, null, null);
            } else if (suffix.startsWith(STATUS) && suffix.endsWith(END)) {
                var status = Task.Status.stored(suffix.substring(STATUS.length(), suffix.length() - END.length()));
                entry = new Entry(id, wiki, null, status, null, null);
            } else if (suffix.startsWith(RESULT) && suffix.endsWith(END)) {
                var fields = JsonParser.parseString(suffix.substring(RESULT.length(), suffix.length() - END.length()))
                        .getAsJsonObject();
                var status = Task.Status.stored(fields.get("status").getAsString());
                var due = fields.has("due") ? LocalDate.parse(fields.get("due").getAsString()) : null;
                String location = fields.has("location") ? Task.normalizeLocation(fields.get("location").getAsString()) : Task.NO_LOCATION;
                entry = new Entry(id, wiki, fields.get("title").getAsString(), status, due, location);
            } else {
                throw new IllegalArgumentException("Некорректная запись в итогах: " + id);
            }
            if (entry.status() == Task.Status.OPEN || entries.putIfAbsent(id, entry) != null)
                throw new IllegalArgumentException("Некорректная задача в итогах: " + id);
        }
        return entries;
    }

    static String write(List<Entry> entries) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        for (var entry : entries) {
            var fields = new JsonObject();
            fields.addProperty("title", entry.title());
            fields.addProperty("status", entry.status().name());
            if (entry.due() != null) fields.addProperty("due", entry.due().toString());
            if (!entry.location().equals(Task.NO_LOCATION)) fields.addProperty("location", entry.location());
            out.append("- ").append(entry.wiki()).append(RESULT).append(JSON.toJson(fields)).append(END).append('\n');
        }
        return out.toString();
    }

    static UUID link(String line) { return Markdown.link(wiki(line)); }

    private static String wiki(String line) {
        int end = line.indexOf("]]");
        return end < 0 ? line : line.substring(0, end + 2);
    }
}
