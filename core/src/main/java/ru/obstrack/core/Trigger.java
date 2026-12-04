package ru.obstrack.core;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

public record Trigger(UUID id, String title, String location, Mode mode, Unit unit, int interval,
                      LocalDate start, Integer deadlineDays) {
    public enum Mode {
        CALENDAR("По календарю"), AFTER_DONE("После выполнения");
        private final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum Unit {
        DAYS("Дни", ChronoUnit.DAYS), MONTHS("Месяцы", ChronoUnit.MONTHS),
        YEARS("Годы", ChronoUnit.YEARS);
        private final String label;
        final ChronoUnit chrono;
        Unit(String label, ChronoUnit chrono) { this.label = label; this.chrono = chrono; }
        @Override public String toString() { return label; }
    }

    public Trigger {
        title = title.strip();
        if (title.isBlank() || title.contains("\n") || title.contains("\r"))
            throw new IllegalArgumentException("Введите название триггера в одну строку");
        if (interval < 1 || (deadlineDays != null && deadlineDays < 0))
            throw new IllegalArgumentException("Интервал должен быть положительным, срок — от нуля");
    }

    LocalDate nextSlot(LocalDate today, List<Task> history) {
        if (today.isBefore(start) || history.stream().anyMatch(t -> t.status() == Task.Status.OPEN)) return null;
        if (mode == Mode.CALENDAR) {
            long periods = unit.chrono.between(start.withDayOfMonth(unit == Unit.DAYS ? start.getDayOfMonth() : 1),
                    today.withDayOfMonth(unit == Unit.DAYS ? today.getDayOfMonth() : 1)) / interval;
            LocalDate slot = start.plus(periods * interval, unit.chrono);
            if (slot.isAfter(today)) slot = start.plus((periods - 1) * interval, unit.chrono);
            if (deadlineDays != null && today.isAfter(slot.plusDays(deadlineDays))) return null;
            return slot;
        }
        LocalDate lastDone = history.stream().filter(t -> t.status() == Task.Status.DONE)
                .map(Task::closedOn).max(LocalDate::compareTo).orElse(null);
        LocalDate slot = lastDone == null ? start : lastDone.plus(interval, unit.chrono);
        return slot.isAfter(today) ? null : slot;
    }

    UUID occurrence(LocalDate date) {
        return UUID.nameUUIDFromBytes((id + ":" + date).getBytes(StandardCharsets.UTF_8));
    }
}
