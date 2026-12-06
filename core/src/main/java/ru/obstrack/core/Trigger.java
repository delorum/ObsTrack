package ru.obstrack.core;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record Trigger(UUID id, String title, String location, Mode mode, Unit unit, int interval,
                      LocalDate start, Integer deadlineDays, Integer afterDays, String details, String motivation) {
    public enum Mode {
        CALENDAR("По календарю"), AFTER_DONE("После выполнения");
        private final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum Unit {
        DAYS("Дни", ChronoUnit.DAYS), WEEKS("Недели", ChronoUnit.WEEKS),
        MONTHS("Месяцы", ChronoUnit.MONTHS),
        YEARS("Годы", ChronoUnit.YEARS);
        private final String label;
        final ChronoUnit chrono;
        Unit(String label, ChronoUnit chrono) { this.label = label; this.chrono = chrono; }
        @Override public String toString() { return label; }
    }

    public Trigger(UUID id, String title, String location, Mode mode, Unit unit, int interval,
                   LocalDate start, Integer deadlineDays) {
        this(id, title, location, mode, unit, interval, start, deadlineDays, null, "", "");
    }

    public Trigger(UUID id, String title, String location, Mode mode, Unit unit, int interval,
                   LocalDate start, Integer deadlineDays, String details, String motivation) {
        this(id, title, location, mode, unit, interval, start, deadlineDays, null, details, motivation);
    }

    public Trigger {
        title = title.strip();
        if (title.isBlank() || title.contains("\n") || title.contains("\r"))
            throw new IllegalArgumentException("Введите название триггера в одну строку");
        if (interval < 1 || (deadlineDays != null && deadlineDays < 0))
            throw new IllegalArgumentException("Интервал должен быть положительным, срок — от нуля");
        if (afterDays != null && afterDays < 0)
            throw new IllegalArgumentException("Введите для «Сделать после» число от нуля");
    }

    LocalDate nextSlot(LocalDate today, boolean hasOpen, LocalDate lastDone) {
        if (today.isBefore(start) || hasOpen) return null;
        if (mode == Mode.CALENDAR) {
            boolean alignMonthStart = unit == Unit.MONTHS || unit == Unit.YEARS;
            LocalDate from = alignMonthStart ? start.withDayOfMonth(1) : start;
            LocalDate to = alignMonthStart ? today.withDayOfMonth(1) : today;
            long periods = unit.chrono.between(from, to) / interval;
            LocalDate slot = start.plus(periods * interval, unit.chrono);
            if (slot.isAfter(today)) slot = start.plus((periods - 1) * interval, unit.chrono);
            if (deadlineDays != null && today.isAfter(slot.plusDays(deadlineDays))) return null;
            return slot;
        }
        LocalDate slot = lastDone == null ? start : lastDone.plus(interval, unit.chrono);
        return slot.isAfter(today) ? null : slot;
    }

    UUID occurrence(LocalDate date) {
        return UUID.nameUUIDFromBytes((id + ":" + date).getBytes(StandardCharsets.UTF_8));
    }
}
