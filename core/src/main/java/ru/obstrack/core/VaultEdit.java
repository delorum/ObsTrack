package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class VaultEdit {
    private final VaultData data;
    private final Journal journal;
    private final Map<UUID, Task> changed = new LinkedHashMap<>();
    private final Map<UUID, Trigger> triggers = new LinkedHashMap<>();
    private final Set<UUID> rebalance = new LinkedHashSet<>();
    private final Map<UUID, Map<UUID, ClosedIndex.Entry>> archives = new LinkedHashMap<>();
    private final Map<LocalDate, List<UUID>> plans = new LinkedHashMap<>();
    private final java.util.Set<LocalDate> expiredPlans = new java.util.HashSet<>();
    private final Map<LocalDate, List<UUID>> results = new LinkedHashMap<>();
    private final List<Journal.Change> writes = new ArrayList<>();
    private List<UUID> backlog;
    private List<String> locations;

    VaultEdit(VaultData data, Journal journal) {
        this.data = data;
        this.journal = journal;
    }

    void put(Task updated) throws IOException {
        Task old = task(updated.id());
        if (updated.equals(old)) return;
        if (updated.trigger() != null && updated.status() == Task.Status.OPEN
                && (old == null || old.status() != Task.Status.OPEN)
                && hasOpenTrigger(updated.trigger(), updated.id()))
            throw new IOException("Для этого триггера уже есть открытая задача");

        changed.put(updated.id(), updated);
        for (var relation : Task.Relation.values()) {
            List<UUID> before = old == null ? List.of() : old.linked(relation);
            List<UUID> after = updated.linked(relation);
            for (UUID id : before) if (!after.contains(id)) backlink(id, relation, updated.id(), false);
            for (UUID id : after) if (!before.contains(id)) backlink(id, relation, updated.id(), true);
            if (old != null && !old.title().equals(updated.title()))
                for (UUID id : after) if (!changed.containsKey(id)) changed.put(id, data.loadTask(id));
        }

        boolean wasOpen = old != null && old.status() == Task.Status.OPEN;
        boolean isOpen = updated.status() == Task.Status.OPEN;
        if (wasOpen && !isOpen) backlog().remove(updated.id());
        if (!wasOpen && isOpen) backlog().add(0, updated.id());
        LocalDate oldDate = old == null ? null : old.closedOn();
        LocalDate newDate = updated.closedOn();
        if (!Objects.equals(oldDate, newDate)) {
            if (oldDate != null) list(results, data.results, oldDate).remove(updated.id());
            if (newDate != null) list(results, data.results, newDate).add(0, updated.id());
        } else if (newDate != null && old.status() != updated.status()) {
            list(results, data.results, newDate);
        }
        if (isOpen && !Objects.equals(BacklogIndex.Entry.from(updated), data.openIndex.get(updated.id()))) backlog();
    }

    boolean schedule(UUID id, LocalDate date, boolean add) {
        List<UUID> list = list(plans, data.plans, date);
        if (!add) return list.remove(id);
        if (list.contains(id)) return false;
        return list.add(id);
    }

    void deletePlansBefore(LocalDate today) throws IOException {
        for (LocalDate day : data.plans.keySet()) {
            if (day.isBefore(today)) {
                data.readExpiredPlan(day);
                expiredPlans.add(day);
                plans.put(day, List.of());
            }
        }
    }

    void refreshDayAliases(LocalDate date, LocalDate today) throws IOException {
        if (!date.isBefore(today)) {
            data.readPlan(date);
            String path = Paths.plan(date);
            String content = data.raw.get(path);
            if (content != null) write(path, Markdown.refreshIndexAliases(content, this::title));
        }
        data.readResults(date);
        String path = Paths.results(date);
        String content = data.raw.get(path);
        if (content != null) write(path, ResultsIndex.refreshAliases(content, this::title));
    }

    void move(UUID id, UUID target, LocalDate date) {
        var list = date == null ? backlog() : list(plans, data.plans, date);
        int source = list.indexOf(id);
        int destination = target == null ? 0 : list.indexOf(target);
        if (source < 0 || destination < 0 || source == destination) return;
        list.remove(source);
        list.add(destination, id);
    }

    void locations(List<String> values) throws IOException {
        locations = List.copyOf(values);
        for (var entry : data.openIndex.values())
            if (!locations.contains(entry.location())) data.loadTask(entry.id());
        for (var entry : data.closedIndex.values())
            if (!locations.contains(entry.location())) data.loadTask(entry.id());
        for (UUID trigger : data.archiveIds())
            for (var entry : data.repeatArchive(trigger).values())
                if (!locations.contains(entry.location())) data.loadTask(entry.id());
        for (Task task : data.tasks.values())
            if (!locations.contains(task.location()))
                put(task.edit(task.title(), task.details(), task.motivation(), task.due(), task.after(),
                        Task.ANYWHERE, task.comments(), task.links()));
        for (Trigger trigger : data.triggers.values())
            if (!locations.contains(trigger.location()))
                trigger(trigger.id(), new Trigger(trigger.id(), trigger.title(), Task.ANYWHERE, trigger.mode(),
                        trigger.unit(), trigger.interval(), trigger.start(), trigger.deadlineDays(),
                        trigger.afterDays(), trigger.details(), trigger.motivation()));
    }

    void trigger(UUID id, Trigger value) { triggers.put(id, value); }

    void compactClosedIndex() {
        data.recentByTrigger.forEach((trigger, entries) -> {
            if (entries.size() > ClosedIndex.RECENT_PER_TRIGGER) rebalance.add(trigger);
        });
    }

    LocalDate lastCompletion(Trigger trigger) throws IOException {
        if (trigger.mode() == Trigger.Mode.CALENDAR) return null;
        return triggerHistory(trigger.id()).values().stream().filter(ClosedIndex.Entry::countsAsCompletion)
                .map(ClosedIndex.Entry::date).max(LocalDate::compareTo).orElse(null);
    }

    void commit() throws IOException {
        for (Task task : changed.values())
            for (var ids : task.links().values())
                for (UUID id : ids)
                    if (!changed.containsKey(id)) data.loadUnindexedTask(id);
        for (LocalDate day : plans.keySet())
            if (!expiredPlans.contains(day)) data.readPlan(day);
        for (LocalDate day : results.keySet()) data.readResults(day);
        if (!plans.isEmpty()) {
            var index = new java.util.TreeMap<>(data.plans);
            update(index, plans);
            write(Paths.PLANS, PlanIndex.write(index));
        }
        var closedIndex = updatedClosedIndex();
        if (closedIndex != null) write(Paths.CLOSED, ClosedIndex.write(closedIndex));
        changed.values().forEach(task -> write(Paths.task(task), Markdown.task(task, this::title)));
        triggers.forEach((id, value) -> write(Paths.trigger(id), value == null ? null : Markdown.trigger(value)));
        if (backlog != null) write(Paths.BACKLOG, BacklogIndex.write(backlog, this::openEntry));
        if (locations != null) write(Paths.LOCATIONS, Markdown.locations(locations));
        plans.forEach((date, ids) -> write(Paths.plan(date), ids.isEmpty() ? null
                : Markdown.index(VaultData.PLAN_HEADING, ids, this::title)));
        results.forEach((date, ids) -> write(Paths.results(date), ids.isEmpty() ? null
                : ResultsIndex.write(ids, this::title, this::closedStatus)));
        journal.commit(writes);
        data.tasks.putAll(changed);
        for (Task task : changed.values()) {
            var entry = BacklogIndex.Entry.from(task);
            if (entry == null) data.openIndex.remove(task.id());
            else data.openIndex.put(task.id(), entry);
        }
        if (closedIndex != null) data.setClosedIndex(closedIndex);
        data.repeatArchives.putAll(archives);
        triggers.forEach((id, value) -> {
            if (value == null) data.triggers.remove(id);
            else data.triggers.put(id, value);
        });
        if (backlog != null) data.backlog = List.copyOf(backlog);
        if (locations != null) data.locations = locations;
        update(data.plans, plans);
        update(data.results, results);
        for (Journal.Change write : writes) {
            if (write.after() == null) data.raw.remove(write.path());
            else data.raw.put(write.path(), write.after());
        }
    }

    private Map<UUID, ClosedIndex.Entry> updatedClosedIndex() throws IOException {
        Map<UUID, ClosedIndex.Entry> updated = null;
        for (Task task : changed.values()) {
            var before = ClosedIndex.Entry.from(data.tasks.get(task.id()));
            var after = ClosedIndex.Entry.from(task);
            if (Objects.equals(before, after)) continue;
            if (task.trigger() != null) {
                rebalance.add(task.trigger());
            } else {
                if (updated == null) updated = new LinkedHashMap<>(data.closedIndex);
                if (after == null) updated.remove(task.id());
                else updated.put(task.id(), after);
            }
        }
        for (UUID trigger : rebalance) {
            var partition = ClosedIndex.partition(triggerHistory(trigger));
            var older = partition.older().getOrDefault(trigger, Map.of());
            if (updated == null) updated = new LinkedHashMap<>(data.closedIndex);
            data.recentByTrigger.getOrDefault(trigger, Map.of()).keySet().forEach(updated.keySet()::remove);
            updated.putAll(partition.recent());
            write(Paths.repeatArchive(trigger), older.isEmpty() ? null : ClosedIndex.write(older));
            archives.put(trigger, Map.copyOf(older));
        }
        return Objects.equals(updated, data.closedIndex) ? null : updated;
    }

    private Map<UUID, ClosedIndex.Entry> triggerHistory(UUID trigger) throws IOException {
        var entries = new LinkedHashMap<>(data.repeatArchive(trigger));
        entries.putAll(data.recentByTrigger.getOrDefault(trigger, Map.of()));
        for (Task task : changed.values()) {
            if (!trigger.equals(task.trigger())) continue;
            var entry = ClosedIndex.Entry.from(task);
            if (entry == null) entries.remove(task.id());
            else entries.put(task.id(), entry);
        }
        return entries;
    }

    private void write(String path, String value) {
        String previous = data.raw.get(path);
        if (!Objects.equals(previous, value)) writes.add(new Journal.Change(path, previous, value));
    }

    private static void update(Map<LocalDate, List<UUID>> target, Map<LocalDate, List<UUID>> values) {
        values.forEach((date, ids) -> {
            if (ids.isEmpty()) target.remove(date);
            else target.put(date, List.copyOf(ids));
        });
    }

    boolean hasOpenTrigger(UUID trigger, UUID excluding) {
        for (var entry : data.openIndex.values())
            if (!entry.id().equals(excluding) && !changed.containsKey(entry.id())
                    && trigger.equals(entry.trigger())) return true;
        for (Task task : changed.values())
            if (!task.id().equals(excluding) && task.status() == Task.Status.OPEN
                    && trigger.equals(task.trigger())) return true;
        return false;
    }

    boolean containsTask(UUID id) throws IOException {
        return changed.containsKey(id) || data.openIndex.containsKey(id) || data.knownClosed(id) != null
                || data.hasTaskFile(id);
    }

    private BacklogIndex.Entry openEntry(UUID id) {
        Task updated = changed.get(id);
        return updated == null ? data.openIndex.get(id) : BacklogIndex.Entry.from(updated);
    }

    private void backlink(UUID other, Task.Relation relation, UUID id, boolean add) throws IOException {
        Task target = changed.get(other);
        if (target == null) target = data.loadTask(other);
        changed.put(other, target.relate(relation.reverse(), id, add));
    }

    private Task.Status closedStatus(UUID id) {
        Task updated = changed.get(id);
        return updated == null ? data.knownClosed(id).status() : updated.status();
    }

    private String title(UUID id) {
        Task updated = changed.get(id);
        return updated == null ? data.title(id) : updated.title();
    }

    private Task task(UUID id) { return changed.getOrDefault(id, data.tasks.get(id)); }

    private List<UUID> backlog() {
        if (backlog == null) backlog = new ArrayList<>(data.backlog);
        return backlog;
    }

    private static List<UUID> list(Map<LocalDate, List<UUID>> changes,
                                   Map<LocalDate, List<UUID>> existing, LocalDate date) {
        return changes.computeIfAbsent(date, key -> new ArrayList<>(existing.getOrDefault(key, List.of())));
    }
}
