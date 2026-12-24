package ru.obstrack.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

final class BacklogIndex {
    static final String HEADING = "Бэклог";
    static final String EMPTY = "# " + HEADING + "\n\n";
    private static final String METADATA = " <!-- obstrack: ";
    private static final Gson JSON = new Gson();

    record Entry(UUID id, String title, LocalDate due, String location, UUID trigger, Boolean indexOnClose, LocalDate planned) {
        static Entry from(Task task) {
            return from(task, task.indexOnClose(), null);
        }

        Entry withPlan(LocalDate date) {
            return new Entry(id, title, due, location, trigger, indexOnClose, date);
        }

        private static Entry from(Task task, Boolean indexOnClose, LocalDate planned) {
            return task.status() == Task.Status.OPEN
                    ? new Entry(task.id(), task.title(), task.due(), task.location(), task.trigger(), indexOnClose, planned)
                    : null;
        }

        boolean matches(Task task) {
            // Older indexes do not include the search setting.
            return equals(from(task, indexOnClose == null ? null : task.indexOnClose(), planned));
        }

        boolean deadlinePassed(LocalDate today) { return due != null && today.isAfter(due); }
    }

    private BacklogIndex() {}

    static String write(List<UUID> order, Function<UUID, Entry> lookup) {
        var out = new StringBuilder(EMPTY);
        for (UUID id : order) {
            Entry entry = lookup.apply(id);
            var fields = new JsonObject();
            fields.addProperty("title", entry.title());
            if (entry.planned() != null) fields.addProperty("planned", entry.planned().toString());
            if (entry.due() != null) fields.addProperty("due", entry.due().toString());
            if (!entry.location().equals(Task.NO_LOCATION)) fields.addProperty("location", entry.location());
            if (entry.trigger() != null) fields.addProperty("trigger", entry.trigger().toString());
            if (entry.indexOnClose() != null) fields.addProperty("index_on_close", entry.indexOnClose());
            out.append("- ").append(Markdown.wiki(id, entry.title())).append(METADATA)
                    .append(JSON.toJson(fields)).append(" -->\n");
        }
        return out.toString();
    }

    static Map<UUID, Entry> read(String markdown) {
        var result = new LinkedHashMap<UUID, Entry>();
        for (String line : Markdown.list(markdown, HEADING)) {
            int boundary = line.lastIndexOf(METADATA);
            if (boundary < 0 || !line.endsWith(" -->"))
                throw new IllegalArgumentException("Для открытой задачи отсутствуют данные индекса");
            String wiki = line.substring(0, boundary);
            UUID id = Markdown.link(wiki);
            var fields = JsonParser.parseString(line.substring(boundary + METADATA.length(), line.length() - 4))
                    .getAsJsonObject();
            String title = fields.get("title").getAsString();
            var due = fields.has("due") ? LocalDate.parse(fields.get("due").getAsString()) : null;
            var planned = fields.has("planned") ? LocalDate.parse(fields.get("planned").getAsString()) : null;
            var location = fields.has("location") ? Task.normalizeLocation(fields.get("location").getAsString()) : Task.NO_LOCATION;
            var trigger = fields.has("trigger") ? UUID.fromString(fields.get("trigger").getAsString()) : null;
            Boolean indexOnClose = fields.has("index_on_close") ? fields.get("index_on_close").getAsBoolean() : null;
            if (!wiki.equals(Markdown.wiki(id, title))
                    || result.putIfAbsent(id, new Entry(id, title, due, location, trigger, indexOnClose, planned)) != null)
                throw new IllegalArgumentException("Некорректная запись об открытой задаче: " + id);
        }
        return result;
    }

    static UUID link(String line) {
        int boundary = line.lastIndexOf(METADATA);
        return Markdown.link(boundary < 0 ? line : line.substring(0, boundary));
    }
}
