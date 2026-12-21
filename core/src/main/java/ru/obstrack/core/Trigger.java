package ru.obstrack.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record Trigger(UUID id, String title, String location, Mode mode, Unit unit, int interval,
                      LocalDate start, Integer deadlineDays, String details, String motivation) {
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
        this(id, title, location, mode, unit, interval, start, deadlineDays, "", "");
    }

    public Trigger {
        title = title.strip();
        location = Task.normalizeLocation(location);
        if (title.isBlank() || title.contains("\n") || title.contains("\r"))
            throw new IllegalArgumentException("Введите название триггера в одну строку");
        if (interval < 1 || (deadlineDays != null && deadlineDays < 0))
            throw new IllegalArgumentException("Интервал должен быть положительным, срок — от нуля");
    }

    @FunctionalInterface
    interface ExistingOccurrence {
        boolean contains(UUID id) throws IOException;
    }

    LocalDate nextSlot(LocalDate today, LocalDate closedOn, ExistingOccurrence used) throws IOException {
        boolean afterClosure = mode == Mode.AFTER_DONE && closedOn != null;
        LocalDate anchor = afterClosure ? closedOn : start;
        long period = afterClosure ? 1 : 0;
        if (!today.isBefore(anchor)) {
            boolean alignMonths = unit == Unit.MONTHS || unit == Unit.YEARS;
            LocalDate from = alignMonths ? anchor.withDayOfMonth(1) : anchor;
            LocalDate to = alignMonths ? today.withDayOfMonth(1) : today;
            period = Math.max(period, unit.chrono.between(from, to) / interval);
        }
        LocalDate slot = anchor.plus(period * interval, unit.chrono);
        while (slot.isBefore(today) || used.contains(occurrence(slot)))
            slot = anchor.plus(++period * interval, unit.chrono);
        return slot;
    }

    UUID occurrence(LocalDate date) {
        return UUID.nameUUIDFromBytes((id + ":" + date).getBytes(StandardCharsets.UTF_8));
    }
}
