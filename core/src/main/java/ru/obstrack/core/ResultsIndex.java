package ru.obstrack.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

final class ResultsIndex {
    static final String HEADING = "Итоги";
    private static final String STATUS = " <!-- obstrack:status ";
    private static final String END = " -->";

    private ResultsIndex() {}

    static Map<UUID, Task.Status> read(String markdown) {
        var entries = new LinkedHashMap<UUID, Task.Status>();
        for (String line : Markdown.list(markdown, HEADING)) {
            UUID id = link(line);
            int marker = statusMarker(line);
            Task.Status status = null;
            if (marker >= 0) {
                if (!line.endsWith(END)) throw new IllegalArgumentException("Некорректный статус в итогах");
                status = Task.Status.valueOf(line.substring(marker + STATUS.length(), line.length() - END.length()));
                if (status == Task.Status.OPEN) throw new IllegalArgumentException("Открытая задача в итогах");
            }
            if (entries.containsKey(id)) throw new IllegalArgumentException("Повторяющаяся задача в итогах");
            // Null marks a legacy line, which contained only a wiki link.
            entries.put(id, status);
        }
        return entries;
    }

    static String write(List<UUID> ids, Function<UUID, String> title, Function<UUID, Task.Status> status) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        for (UUID id : ids) {
            out.append("- ").append(Markdown.wiki(id, title.apply(id)))
                    .append(STATUS).append(status.apply(id).name()).append(END).append('\n');
        }
        return out.toString();
    }

    static String refreshAliases(String markdown, Function<UUID, String> title) {
        return Markdown.refreshIndexRows(markdown, line -> {
            UUID id = link(line);
            int marker = statusMarker(line);
            return Markdown.wiki(id, title.apply(id)) + (marker < 0 ? "" : line.substring(marker));
        });
    }

    static UUID link(String line) {
        int marker = statusMarker(line);
        return Markdown.link(marker < 0 ? line : line.substring(0, marker));
    }

    private static int statusMarker(String line) {
        int end = line.indexOf("]]");
        return end >= 0 && line.startsWith(STATUS, end + 2) ? end + 2 : -1;
    }
}
