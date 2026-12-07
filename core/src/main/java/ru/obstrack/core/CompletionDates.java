package ru.obstrack.core;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class CompletionDates {
    private static final String HEADING = "Состояние триггеров";
    private static final Comparator<Entry> BY_DATE = Comparator.comparing(Entry::date).thenComparing(Entry::task);

    record Entry(LocalDate date, UUID task) {
        static Entry from(Task task) {
            if (task == null || (task.status() != Task.Status.DONE && task.status() != Task.Status.CANCELLED))
                return null;
            return new Entry(task.closedOn(), task.id());
        }

        static Entry latest(Entry first, Entry second) {
            return BY_DATE.compare(first, second) >= 0 ? first : second;
        }
    }

    private CompletionDates() {}

    static Map<UUID, Entry> read(String input) {
        var dates = new TreeMap<UUID, Entry>();
        for (String line : Markdown.list(input, HEADING)) {
            String[] fields = line.split(" ", -1);
            if (fields.length != 3) throw new IllegalArgumentException("Некорректная запись состояния: " + line);
            var trigger = UUID.fromString(fields[0]);
            var task = UUID.fromString(fields[2]);
            var date = LocalDate.parse(fields[1]);
            if (!trigger.toString().equals(fields[0]) || !task.toString().equals(fields[2])
                    || dates.putIfAbsent(trigger, new Entry(date, task)) != null)
                throw new IllegalArgumentException("Некорректная запись состояния: " + line);
        }
        return dates;
    }

    static String write(Map<UUID, Entry> dates) {
        var out = new StringBuilder("# ").append(HEADING).append("\n\n");
        new TreeMap<>(dates).forEach((trigger, entry) -> out.append("- ").append(trigger)
                .append(' ').append(entry.date()).append(' ').append(entry.task()).append('\n'));
        return out.toString();
    }
}
