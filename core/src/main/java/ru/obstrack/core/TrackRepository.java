package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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

    public void open() throws IOException {
        data = null;
        journal.recover();
        var children = VaultData.trackedChildren(storage, Paths.ROOT);
        if (children == null || children.isEmpty()) initialize();
        data = VaultData.loadIndexed(storage);
    }

    public void synchronize(LocalDate today) throws IOException {
        journal.recover();
        VaultData.synchronize(storage, journal, today);
        data = VaultData.loadIndexed(storage);
    }

    public Task task(UUID id) throws IOException {
        return data.loadTask(id);
    }

    private void initialize() throws IOException {
        var changes = new ArrayList<Journal.Change>();
        changes.add(new Journal.Change(Paths.SCHEMA, null, FORMAT));
        changes.add(new Journal.Change(Paths.BACKLOG, null, BacklogIndex.EMPTY));
        changes.add(new Journal.Change(Paths.PLANS, null, PlanIndex.write(Map.of())));
        changes.add(new Journal.Change(Paths.CLOSED, null, ClosedIndex.write(Map.of())));
        changes.add(new Journal.Change(Paths.LOCATIONS, null, Markdown.locations(DEFAULT_LOCATIONS)));
        journal.commit(changes, List.of(Paths.TASKS, Paths.DAYS, Paths.TRIGGERS));
    }

    public Board board(LocalDate today) {
        if (data == null) throw new IllegalStateException("Сначала откройте хранилище");
        return new Board(data, today);
    }

    public void save(Task original, Task updated, LocalDate planned, OffsetDateTime now) throws IOException {
        save(original, updated, null, planned, now);
    }

    public void save(Task original, Task updated, LocalDate previousPlan, LocalDate planned,
                     OffsetDateTime now) throws IOException {
        if (original == null
                ? data.openIndex.containsKey(updated.id()) || data.closedIndex.containsKey(updated.id())
                : !Objects.equals(task(updated.id()), original))
            throw new IOException("Задача уже изменилась. Откройте её заново.");
        if (original == null && updated.status() != Task.Status.OPEN)
            throw new IOException("Новая задача должна быть в статусе «Не сделано».");
        LocalDate today = now.toLocalDate();
        if (original != null) {
            if (!original.created().equals(updated.created()))
                throw new IOException("Дату создания задачи нельзя изменить.");
            if (original.status() != updated.status()
                    && (original.deadlinePassed(today) || updated.deadlinePassed(today)))
                throw new IOException("Срок истёк. Статус задачи нельзя изменить.");
            if (original.deadlinePassed(today) && !Objects.equals(original.due(), updated.due()))
                throw new IOException("Срок задачи уже истёк.");
        }
        if (!data.locations.contains(updated.location())) throw new IOException("Местоположение больше не существует");
        if (updated.status() == Task.Status.OPEN && planned != null) requirePlanningDate(planned, today, updated.due());
        boolean changePlan = updated.status() == Task.Status.OPEN && !Objects.equals(previousPlan, planned);
        if (changePlan) {
            if (previousPlan != null && (previousPlan.isBefore(today)
                    || !data.plans.getOrDefault(previousPlan, List.of()).contains(updated.id())))
                throw new IOException("План задачи изменился. Откройте её заново.");
        }
        var edit = new VaultEdit(data, journal);
        updated = withEditHistory(original, updated, now);
        if (changePlan) {
            if (previousPlan != null) edit.schedule(updated.id(), previousPlan, false);
            if (planned != null && edit.schedule(updated.id(), planned, true))
                updated = plannedComment(updated, planned, now);
        }
        edit.put(updated);
        if (original != null && original.status() == Task.Status.OPEN && updated.status() != Task.Status.OPEN) {
            var trigger = data.triggers.get(updated.trigger());
            if (trigger != null && !edit.hasOpenTrigger(trigger.id(), null)) {
                LocalDate completed = lastDone(trigger);
                if (updated.status() == Task.Status.DONE && (completed == null || updated.closedOn().isAfter(completed)))
                    completed = updated.closedOn();
                addOccurrence(edit, trigger, completed, now);
            }
        }
        edit.commit();
    }

    public void status(UUID id, Task.Status status, LocalDate closedOn, OffsetDateTime now) throws IOException {
        Task original = task(id);
        save(original, original.changeStatus(status, closedOn, now), null, now);
    }

    public void schedule(UUID id, LocalDate date, boolean add, OffsetDateTime now) throws IOException {
        var edit = new VaultEdit(data, journal);
        if (add) {
            Task task = task(id);
            if (task.status() != Task.Status.OPEN) throw new IOException("Задача уже закрыта");
            requirePlanningDate(date, now.toLocalDate(), task.due());
            if (edit.schedule(id, date, true)) edit.put(plannedComment(task, date, now));
        } else {
            edit.schedule(id, date, false);
        }
        edit.commit();
    }

    public void reschedule(UUID id, LocalDate from, LocalDate to, OffsetDateTime now) throws IOException {
        Task current = task(id);
        if (current.status() != Task.Status.OPEN) throw new IOException("Задача уже закрыта");
        save(current, current, from, to, now);
    }

    public void openDay(LocalDate date, LocalDate today) throws IOException {
        var edit = new VaultEdit(data, journal);
        edit.refreshDayAliases(date, today);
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

    public void saveTrigger(Trigger trigger, OffsetDateTime now) throws IOException {
        if (!data.locations.contains(trigger.location())) throw new IOException("Местоположение больше не существует");
        var edit = new VaultEdit(data, journal);
        edit.trigger(trigger.id(), trigger);
        if (!edit.hasOpenTrigger(trigger.id(), null)) addOccurrence(edit, trigger, lastDone(trigger), now);
        edit.commit();
    }

    public void deleteTrigger(UUID id) throws IOException {
        var edit = new VaultEdit(data, journal);
        edit.trigger(id, null);
        edit.commit();
    }

    public record Refresh(int cancelled, int added) {}

    public int pendingExpirations(LocalDate today) {
        return (int) data.openIndex.values().stream().filter(entry -> entry.deadlinePassed(today)).count();
    }

    public Refresh refresh(OffsetDateTime now) throws IOException {
        return refresh(now, Integer.MAX_VALUE);
    }

    public Refresh refresh(OffsetDateTime now, int expirationLimit) throws IOException {
        if (expirationLimit < 1) throw new IllegalArgumentException("Лимит должен быть больше нуля");
        var today = now.toLocalDate();
        var edit = new VaultEdit(data, journal);
        edit.deletePlansBefore(today);
        int cancelled = 0;
        boolean moreExpired = false;
        var openTriggers = new HashSet<UUID>();
        for (UUID id : data.backlog) {
            var entry = data.openIndex.get(id);
            if (entry.deadlinePassed(today)) {
                if (cancelled == expirationLimit) {
                    moreExpired = true;
                    continue;
                }
                var task = task(id);
                edit.put(task.changeStatus(Task.Status.CANCELLED, today, now));
                cancelled++;
            } else if (entry.trigger() != null) {
                openTriggers.add(entry.trigger());
            }
        }
        if (moreExpired) {
            edit.commit();
            return new Refresh(cancelled, 0);
        }

        var lastDone = new HashMap<UUID, LocalDate>();
        for (var entry : data.closedIndex.values()) {
            if (entry.trigger() != null && entry.status() == Task.Status.DONE)
                lastDone.merge(entry.trigger(), entry.date(), (left, right) -> left.isAfter(right) ? left : right);
        }
        int added = 0;
        for (Trigger trigger : data.triggers.values()) {
            if (openTriggers.contains(trigger.id())) continue;
            addOccurrence(edit, trigger, lastDone.get(trigger.id()), now);
            added++;
        }
        edit.commit();
        return new Refresh(cancelled, added);
    }

    private LocalDate lastDone(Trigger trigger) {
        if (trigger.mode() == Trigger.Mode.CALENDAR) return null;
        return data.closedIndex.values().stream()
                .filter(entry -> trigger.id().equals(entry.trigger()) && entry.status() == Task.Status.DONE)
                .map(ClosedIndex.Entry::date).max(LocalDate::compareTo).orElse(null);
    }

    private static void addOccurrence(VaultEdit edit, Trigger trigger, LocalDate lastDone,
                                      OffsetDateTime now) throws IOException {
        var today = now.toLocalDate();
        LocalDate slot = trigger.nextSlot(today, lastDone, edit::containsTask);
        LocalDate planned = slot.isBefore(today) ? today : slot;
        LocalDate dueStart = trigger.mode() == Trigger.Mode.AFTER_DONE ? planned : slot;
        LocalDate due = trigger.deadlineDays() == null ? null : dueStart.plusDays(trigger.deadlineDays());
        Integer delay = trigger.afterDays();
        // The backlog shows a task starting on the day after its stored date.
        LocalDate after = delay == null || delay == 0 ? null : today.plusDays(delay - 1L);
        UUID id = trigger.occurrence(slot);
        Task task = Task.create(id, trigger.title(), trigger.location(), now, due, after, trigger.id(),
                trigger.details(), trigger.motivation()).comment(now, "Задача создана");
        edit.put(plannedComment(task, planned, now));
        edit.schedule(id, planned, true);
    }

    private static Task withEditHistory(Task original, Task updated, OffsetDateTime now) {
        if (original == null) return updated.comment(updated.created(), "Задача создана");
        updated = recordChange(updated, now, "Заголовок изменён", original.title(), updated.title());
        updated = recordChange(updated, now, "Детали реализации изменены", original.details(), updated.details());
        return recordChange(updated, now, "Мотивация изменена", original.motivation(), updated.motivation());
    }

    private static Task recordChange(Task task, OffsetDateTime now, String label, String before, String after) {
        if (before.equals(after)) return task;
        return task.comment(now, label + "\nБыло:\n" + (before.isBlank() ? "—" : before)
                + "\nСтало:\n" + (after.isBlank() ? "—" : after));
    }

    private static Task plannedComment(Task task, LocalDate date, OffsetDateTime now) {
        return task.comment(now, "Задача запланирована на " + date);
    }

    private static void requirePlanningDate(LocalDate date, LocalDate today, LocalDate due) throws IOException {
        if (date.isBefore(today)) throw new IOException("Запланировать задачу можно на сегодня или на будущую дату.");
        if (due != null && date.isAfter(due))
            throw new IOException("Выберите дату не позже срока «Сделать до» (" + due + ").");
    }

}
