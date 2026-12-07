package ru.obstrack.core;

import java.io.IOException;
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

    @FunctionalInterface
    interface ExistingOccurrence {
        boolean contains(UUID id) throws IOException;
    }

    LocalDate nextSlot(LocalDate today, LocalDate lastCompletion, ExistingOccurrence used) throws IOException {
        if (mode == Mode.AFTER_DONE) {
            LocalDate slot = lastCompletion == null ? start : lastCompletion.plus(interval, unit.chrono);
            while (used.contains(occurrence(slot))) slot = slot.plus(interval, unit.chrono);
            return slot;
        }

        long period = today.isBefore(start) ? 0 : calendarPeriod(today);
        LocalDate slot = calendarSlot(period);
        while ((deadlineDays != null && today.isAfter(slot.plusDays(deadlineDays))) || used.contains(occurrence(slot)))
            slot = calendarSlot(++period);
        return slot;
    }

    private long calendarPeriod(LocalDate date) {
        boolean alignMonths = unit == Unit.MONTHS || unit == Unit.YEARS;
        LocalDate from = alignMonths ? start.withDayOfMonth(1) : start;
        LocalDate to = alignMonths ? date.withDayOfMonth(1) : date;
        long period = unit.chrono.between(from, to) / interval;
        return calendarSlot(period).isAfter(date) ? period - 1 : period;
    }

    private LocalDate calendarSlot(long period) {
        return start.plus(period * interval, unit.chrono);
    }

    UUID occurrence(LocalDate date) {
        return UUID.nameUUIDFromBytes((id + ":" + date).getBytes(StandardCharsets.UTF_8));
    }
}
