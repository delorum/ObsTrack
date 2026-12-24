package ru.obstrack.core;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record Task(UUID id, String title, String details, String motivation, Status status,
                   OffsetDateTime created, OffsetDateTime statusChanged, LocalDate closedOn,
                   LocalDate due, boolean indexOnClose, String location, UUID trigger,
                   List<Comment> comments, Map<Relation, List<UUID>> links) {
    public static final String NO_LOCATION = "";
    public static final String NO_LOCATION_LABEL = "Любое";

    static String normalizeLocation(String value) {
        return value == null || NO_LOCATION_LABEL.equals(value) ? NO_LOCATION : value;
    }

    public static String locationLabel(String location) {
        return location.isEmpty() ? NO_LOCATION_LABEL : location;
    }

    public enum Status {
        OPEN("Не сделано"), DONE("Сделано"), CANCELLED("Отменено");
        public final String label;
        Status(String label) { this.label = label; }
        static Status stored(String value) { return value.equals("DUPLICATE") ? CANCELLED : valueOf(value); }
        @Override public String toString() { return label; }
    }

    public enum Relation {
        PARENTS("Родители", "parents"), CHILDREN("Подзадачи", "children"),
        RELATED("Связанные", "related"), DUPLICATES("Дублирует", "duplicates"),
        DUPLICATED_BY("Дубликаты", "duplicated_by"),
        DEPENDS_ON("Зависит от", "depends_on"), BLOCKS("Блокирует", "blocks");
        public final String label;
        public final String key;
        Relation(String label, String key) { this.label = label; this.key = key; }
        @Override public String toString() { return label; }
        public Relation reverse() {
            return switch (this) {
                case PARENTS -> CHILDREN;
                case CHILDREN -> PARENTS;
                case RELATED -> RELATED;
                case DUPLICATES -> DUPLICATED_BY;
                case DUPLICATED_BY -> DUPLICATES;
                case DEPENDS_ON -> BLOCKS;
                case BLOCKS -> DEPENDS_ON;
            };
        }
    }

    public record Comment(UUID id, OffsetDateTime date, String text, boolean statusChange) {
        public Comment {
            Objects.requireNonNull(id);
            Objects.requireNonNull(date);
            if (text.isBlank()) throw new IllegalArgumentException("Пустой комментарий");
        }
    }

    public Task {
        title = title.strip();
        if (title.isEmpty() || title.lines().count() > 1 || title.contains("\r") || title.contains("\n"))
            throw new IllegalArgumentException("Введите заголовок в одну строку");
        if ((status == Status.OPEN) != (closedOn == null))
            throw new IllegalArgumentException("Дата закрытия не соответствует статусу");
        location = normalizeLocation(location);
        var orderedComments = new ArrayList<>(comments);
        orderedComments.sort(Comparator.comparing(Comment::date, OffsetDateTime.timeLineOrder()).reversed());
        comments = List.copyOf(orderedComments);
        if (comments.stream().map(Comment::id).distinct().count() != comments.size())
            throw new IllegalArgumentException("Повторяющийся комментарий");
        var copy = new EnumMap<Relation, List<UUID>>(Relation.class);
        links.forEach((type, ids) -> {
            if (ids.contains(id) || ids.stream().distinct().count() != ids.size())
                throw new IllegalArgumentException("Некорректная связь задачи");
            if (!ids.isEmpty()) copy.put(type, List.copyOf(ids));
        });
        links = Map.copyOf(copy);
    }

    public static Task create(UUID id, String title, String location, OffsetDateTime now,
                              LocalDate due, UUID trigger) {
        return create(id, title, location, now, due, trigger, "", "");
    }

    static Task create(UUID id, String title, String location, OffsetDateTime now, LocalDate due,
                       UUID trigger, String details, String motivation) {
        return new Task(id, title, details, motivation, Status.OPEN, now, now, null, due, true,
                location, trigger, List.of(), Map.of());
    }

    public Task edit(String title, String details, String motivation, LocalDate due,
                     boolean indexOnClose, String location, List<Comment> comments,
                     Map<Relation, List<UUID>> links) {
        return new Task(id, title, details, motivation, status, created, statusChanged, closedOn,
                due, indexOnClose, location, trigger, comments, links);
    }

    public LocalDate planOnReopen(LocalDate today) {
        return today.equals(closedOn) ? today : null;
    }

    public Task changeStatus(Status next, LocalDate date, OffsetDateTime now) {
        if (next == Status.OPEN) date = null;
        if (next == status && Objects.equals(date, closedOn)) return this;
        var history = new ArrayList<>(comments);
        var changes = new ArrayList<String>();
        if (next != status) changes.add(changeText("Статус изменён", status, next));
        if (!Objects.equals(closedOn, date)) changes.add(changeText("Дата закрытия изменена", closedOn, date));
        String message = String.join("\n\n", changes);
        if (next == Status.DONE && date != null && date.isBefore(now.toLocalDate()))
            message += "\nВыполнено задним числом: " + date;
        history.add(0, new Comment(UUID.randomUUID(), now, message, true));
        return new Task(id, title, details, motivation, next, created, next == status ? statusChanged : now,
                date, due, indexOnClose, location, trigger, history, links);
    }

    static String changeText(String label, Object before, Object after) {
        return label + "\nБыло:\n" + historyValue(before) + "\nСтало:\n" + historyValue(after);
    }

    private static String historyValue(Object value) {
        return value == null || value.toString().isBlank() ? "—" : value.toString();
    }

    Task recordChange(OffsetDateTime now, String label, Object before, Object after) {
        return Objects.equals(before, after) ? this : comment(now, changeText(label, before, after));
    }

    Task comment(OffsetDateTime now, String text) {
        var history = new ArrayList<>(comments);
        history.add(0, new Comment(UUID.randomUUID(), now, text, false));
        return edit(title, details, motivation, due, indexOnClose, location, history, links);
    }

    public Task relate(Relation type, UUID other, boolean add) {
        var changed = new EnumMap<Relation, List<UUID>>(Relation.class);
        changed.putAll(links);
        var ids = new ArrayList<>(linked(type));
        if (add && !ids.contains(other)) ids.add(other);
        if (!add) ids.remove(other);
        changed.put(type, ids);
        return edit(title, details, motivation, due, indexOnClose, location, comments, changed);
    }

    public boolean deadlinePassed(LocalDate today) { return due != null && today.isAfter(due); }

    public List<UUID> linked(Relation type) { return links.getOrDefault(type, List.of()); }
}
