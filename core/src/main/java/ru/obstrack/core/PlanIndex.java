package ru.obstrack.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Read-only importer for format 1. */
final class PlanIndex {
    private static final String HEADING = "Планы";

    private PlanIndex() {}

    static Map<LocalDate, List<UUID>> read(String input) {
        var days = new TreeMap<LocalDate, List<UUID>>();
        for (String line : Markdown.list(input, HEADING)) {
            String[] fields = line.split(" ", -1);
            if (fields.length != 2) throw new IllegalArgumentException("Некорректная запись плана: " + line);
            var day = LocalDate.parse(fields[0]);
            var id = UUID.fromString(fields[1]);
            if (!id.toString().equals(fields[1])) throw new IllegalArgumentException("Некорректный UUID: " + fields[1]);
            days.computeIfAbsent(day, key -> new ArrayList<>()).add(id);
        }
        days.replaceAll((day, ids) -> List.copyOf(ids));
        return days;
    }
}
