package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static ru.obstrack.core.VaultData.*;

/** The app uses this repository from one background executor. */
public final class TrackRepository {
    private final Storage storage;
    private final Journal journal;
    private VaultData data;

    public TrackRepository(Storage storage, Journal.Buffer buffer) {
        this.storage = storage;
        journal = new Journal(storage, buffer);
    }

    public void open(OffsetDateTime now) throws IOException {
        data = null;
        journal.recover();
        var children = storage.children(Paths.ROOT);
        if (children == null || children.isEmpty()) initialize(now.toLocalDate());
        data = VaultData.load(storage);
    }

    private void initialize(LocalDate date) throws IOException {
        var changes = new ArrayList<Journal.Change>();
        changes.add(new Journal.Change(Paths.SCHEMA, null, FORMAT));
        changes.add(new Journal.Change(Paths.BACKLOG, null, "# " + BACKLOG_HEADING + "\n\n"));
        changes.add(new Journal.Change(Paths.LOCATIONS, null, Markdown.locations(DEFAULT_LOCATIONS)));
        for (Trigger trigger : DefaultTriggers.forDate(date))
            changes.add(new Journal.Change(Paths.trigger(trigger.id()), null, Markdown.trigger(trigger)));
        journal.commit(changes, List.of(Paths.TASKS, Paths.DAYS, Paths.TRIGGERS));
    }

    public Board board(LocalDate today) {
        if (data == null) throw new IllegalStateException("Сначала откройте хранилище");
        return new Board(data, today);
    }

    public void save(Task original, Task updated, LocalDate planned, OffsetDateTime now) throws IOException {
        if (!Objects.equals(data.tasks.get(updated.id()), original))
            throw new IOException("Задача уже изменилась. Откройте её заново.");
        if (original == null && updated.status() != Task.Status.OPEN)
            throw new IOException("Новая задача должна быть в статусе «Не сделано».");
        LocalDate today = now.toLocalDate();
        if (original != null && original.status() != Task.Status.OPEN) {
            if (updated.status() == Task.Status.OPEN
                    && (original.reopeningLocked(today) || updated.deadlinePassed(today)))
                throw new IOException("Срок истёк. Задачу нельзя переоткрыть.");
            if (original.reopeningLocked(today) && !Objects.equals(original.due(), updated.due()))
                throw new IOException("Срок закрытой задачи уже истёк.");
        }
        if (!data.locations.contains(updated.location())) throw new IOException("Местоположение больше не существует");
        if (planned != null && updated.status() == Task.Status.OPEN) requirePlanningDate(planned, today);
        var edit = new VaultEdit(data, journal);
        edit.put(updated);
        if (planned != null && updated.status() == Task.Status.OPEN) edit.schedule(updated.id(), planned, true);
        edit.commit();
    }

    public void status(UUID id, Task.Status status, LocalDate closedOn, OffsetDateTime now) throws IOException {
        Task original = require(id);
        save(original, original.changeStatus(status, closedOn, now), null, now);
    }

    public void schedule(UUID id, LocalDate date, boolean add, LocalDate today) throws IOException {
        if (add) requirePlanningDate(date, today);
        if (add && require(id).status() != Task.Status.OPEN) throw new IOException("Задача уже закрыта");
        var edit = new VaultEdit(data, journal);
        edit.schedule(id, date, add);
        edit.commit();
    }

    /** Null date means backlog. Null target moves to the top of the selected list. */
    public void move(UUID id, UUID target, LocalDate date) throws IOException {
        var edit = new VaultEdit(data, journal);
        edit.move(id, target, date);
        edit.commit();
    }

    public void locations(List<String> values) throws IOException {
        validateLocations(values);
        var edit = new VaultEdit(data, journal);
        edit.locations(values);
        edit.commit();
    }

    public void saveTrigger(Trigger trigger) throws IOException {
        if (!data.locations.contains(trigger.location())) throw new IOException("Местоположение больше не существует");
        var edit = new VaultEdit(data, journal);
        edit.trigger(trigger.id(), trigger);
        edit.commit();
    }

    public void deleteTrigger(UUID id) throws IOException {
        var edit = new VaultEdit(data, journal);
        edit.trigger(id, null);
        edit.commit();
    }

    public record Refresh(int cancelled, int added) {}

    public Refresh refresh(OffsetDateTime now) throws IOException {
        var today = now.toLocalDate();
        var edit = new VaultEdit(data, journal);
        int cancelled = 0;
        Map<UUID, List<Task>> history = new HashMap<>();
        for (Task current : data.tasks.values()) {
            Task task = current;
            if (task.status() == Task.Status.OPEN && task.deadlinePassed(today)) {
                task = task.changeStatus(Task.Status.CANCELLED, today, now);
                edit.put(task);
                cancelled++;
            }
            if (task.trigger() != null) history.computeIfAbsent(task.trigger(), key -> new ArrayList<>()).add(task);
        }
        int added = 0;
        for (Trigger trigger : data.triggers.values()) {
            LocalDate slot = trigger.nextSlot(today, history.getOrDefault(trigger.id(), List.of()));
            if (slot == null) continue;
            UUID id = trigger.occurrence(slot);
            if (data.tasks.containsKey(id)) continue;
            LocalDate dueStart = trigger.mode() == Trigger.Mode.AFTER_DONE ? today : slot;
            LocalDate due = trigger.deadlineDays() == null ? null : dueStart.plusDays(trigger.deadlineDays());
            edit.put(Task.create(id, trigger.title(), trigger.location(), now, due, trigger.id()));
            added++;
        }
        edit.commit();
        return new Refresh(cancelled, added);
    }

    private static void requirePlanningDate(LocalDate date, LocalDate today) throws IOException {
        if (date.isBefore(today)) throw new IOException("Запланировать задачу можно на сегодня или на будущую дату.");
    }

    private Task require(UUID id) throws IOException {
        Task task = data.tasks.get(id);
        if (task == null) throw new IOException("Задача не найдена: " + id);
        return task;
    }
}
