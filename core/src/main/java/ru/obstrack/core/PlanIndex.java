package ru.obstrack.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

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

    static String write(Map<LocalDate, List<UUID>> days) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        days.forEach((day, ids) -> ids.forEach(id -> out.append("- ").append(day).append(' ').append(id).append('\n')));
        return out.toString();
    }
}
