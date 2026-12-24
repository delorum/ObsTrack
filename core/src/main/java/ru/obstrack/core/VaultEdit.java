package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class VaultEdit {
    private final VaultData data;
    private final Journal journal;
    private final Map<UUID, Task> changed = new LinkedHashMap<>();
    private final Map<UUID, Trigger> triggers = new LinkedHashMap<>();
    private final Map<LocalDate, List<UUID>> plans = new LinkedHashMap<>();
    private final java.util.Set<LocalDate> expiredPlans = new java.util.HashSet<>();
    private final Map<LocalDate, List<ResultsIndex.Entry>> results = new LinkedHashMap<>();
    private final List<Journal.Change> writes = new ArrayList<>();
    private List<UUID> backlog;
    private final Map<UUID, List<TriggerHistory.Entry>> histories = new LinkedHashMap<>();
    private List<String> locations;

    VaultEdit(VaultData data, Journal journal) {
        this.data = data;
        this.journal = journal;
    }

    void put(Task updated, OffsetDateTime now) throws IOException {
        Task old = task(updated.id());
        if (updated.equals(old)) return;
        if (updated.trigger() != null && updated.status() == Task.Status.OPEN
                && (old == null || old.status() != Task.Status.OPEN)
                && hasOpenTrigger(updated.trigger(), updated.id()))
            throw new IOException("Для этого триггера уже есть открытая задача");

        if (old != null) updated = withEditHistory(old, updated, now);
        changed.put(updated.id(), updated);
        for (var relation : Task.Relation.values()) {
            List<UUID> before = old == null ? List.of() : old.linked(relation);
            List<UUID> after = updated.linked(relation);
            for (UUID id : before) if (!after.contains(id)) backlink(id, relation, updated.id(), false, now);
            for (UUID id : after) if (!before.contains(id)) backlink(id, relation, updated.id(), true, now);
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
            if (oldDate != null) dayResults(oldDate).removeIf(entry -> entry.id().equals(old.id()));
            if (newDate != null) dayResults(newDate).add(0, ResultsIndex.Entry.from(updated));
        } else if (newDate != null) {
            var summary = ResultsIndex.Entry.from(updated);
            if (!summary.equals(ResultsIndex.Entry.from(old))) replaceDayResult(newDate, summary);
        }
        if (isOpen && !Objects.equals(BacklogIndex.Entry.from(updated), data.openIndex.get(updated.id()))) backlog();
        trackHistory(old, updated);
    }

    boolean schedule(UUID id, LocalDate date, boolean add) {
        List<UUID> list = list(plans, data.plans, date);
        if (!add) return list.remove(id);
        if (list.contains(id)) return false;
        return list.add(id);
    }

    LocalDate replacePlan(UUID id, LocalDate today, LocalDate target) {
        LocalDate previous = null;
        for (var entry : data.plans.entrySet()) {
            LocalDate day = entry.getKey();
            if (day.isBefore(today) || !entry.getValue().contains(id)) continue;
            if (previous == null) previous = day;
            if (!day.equals(target)) schedule(id, day, false);
        }
        if (target != null && !data.plans.getOrDefault(target, List.of()).contains(id))
            schedule(id, target, true);
        return previous;
    }

    // Older versions could add another date from the scheduled search results.
    void repairDuplicatePlans(LocalDate today) throws IOException {
        var first = new HashMap<UUID, LocalDate>();
        var duplicates = new HashMap<UUID, List<LocalDate>>();
        data.plans.forEach((date, ids) -> {
            if (date.isBefore(today)) return;
            for (UUID id : ids) {
                LocalDate previous = first.putIfAbsent(id, date);
                if (previous != null && !previous.equals(date))
                    duplicates.computeIfAbsent(id, key -> new ArrayList<>(List.of(previous))).add(date);
            }
        });
        for (var entry : duplicates.entrySet()) {
            UUID id = entry.getKey();
            var dates = entry.getValue();
            LocalDate keep = lastPlannedDate(data.loadTask(id), dates);
            for (LocalDate day : dates)
                if (!day.equals(keep)) schedule(id, day, false);
        }
    }

    private static LocalDate lastPlannedDate(Task task, List<LocalDate> dates) {
        for (var comment : task.comments()) {
            if (!comment.text().startsWith("Дата плана изменена\nБыло:\n")) continue;
            for (LocalDate day : dates)
                if (comment.text().endsWith("\nСтало:\n" + day)) return day;
            break;
        }
        return dates.get(0);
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
        var entries = data.readResults(date);
        if (!entries.isEmpty()) results.put(date, entries.stream().map(ResultsIndex.Entry::refreshAlias).toList());
    }

    void move(UUID id, UUID target, LocalDate date) {
        var list = date == null ? backlog() : list(plans, data.plans, date);
        int source = list.indexOf(id);
        int destination = target == null ? 0 : list.indexOf(target);
        if (source < 0 || destination < 0 || source == destination) return;
        list.remove(source);
        list.add(destination, id);
    }

    void locations(List<String> values, OffsetDateTime now) throws IOException {
        locations = List.copyOf(values);
        for (var entry : data.openIndex.values())
            if (!entry.location().isEmpty() && !locations.contains(entry.location())) data.loadTask(entry.id());
        for (var entry : data.closedIndex.values())
            if (!entry.location().isEmpty() && !locations.contains(entry.location())) data.loadTask(entry.id());
        for (Task task : data.tasks.values())
            if (!task.location().isEmpty() && !locations.contains(task.location()))
                put(task.edit(task.title(), task.details(), task.motivation(), task.due(), task.indexOnClose(),
                        Task.NO_LOCATION, task.comments(), task.links()), now);
        for (Trigger trigger : data.triggers.values())
            if (!trigger.location().isEmpty() && !locations.contains(trigger.location()))
                trigger(trigger.id(), new Trigger(trigger.id(), trigger.title(), Task.NO_LOCATION, trigger.mode(),
                        trigger.unit(), trigger.interval(), trigger.start(), trigger.deadlineDays(),
                        trigger.details(), trigger.motivation()));
    }

    void trigger(UUID id, Trigger value) { triggers.put(id, value); }

    List<TriggerHistory.Entry> history(UUID id) throws IOException {
        var changedHistory = histories.get(id);
        return changedHistory == null ? data.history(id) : changedHistory;
    }

    List<TriggerHistory.Entry> ensureHistory(UUID id) throws IOException {
        var entries = history(id);
        if (histories.containsKey(id) || data.raw.containsKey(Paths.triggerHistory(id))) return entries;
        for (var entry : data.openIndex.values()) {
            if (id.equals(entry.trigger())) {
                entries = List.of(TriggerHistory.Entry.from(data.loadTask(entry.id())));
                break;
            }
        }
        histories.put(id, entries);
        return entries;
    }

    private void trackHistory(Task original, Task updated) throws IOException {
        UUID id = updated.trigger();
        if (id == null || !(triggers.containsKey(id) ? triggers.get(id) != null : data.triggers.containsKey(id))) return;
        var entry = TriggerHistory.Entry.from(updated);
        if (original != null && entry.equals(TriggerHistory.Entry.from(original))) return;

        var entries = new ArrayList<>(history(id));
        if (original == null) {
            entries.add(0, entry);
            histories.put(id, TriggerHistory.latest(entries));
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id().equals(updated.id())) {
                entries.set(i, entry);
                histories.put(id, List.copyOf(entries));
                return;
            }
        }
        // An open occurrence from an older app version may predate the history file.
        if (original.status() == Task.Status.OPEN && !data.raw.containsKey(Paths.triggerHistory(id)))
            histories.put(id, List.of(entry));
    }

    void commit() throws IOException {
        for (Task task : changed.values())
            for (var ids : task.links().values())
                for (UUID id : ids)
                    if (!changed.containsKey(id)) data.loadUnindexedTask(id);
        for (LocalDate day : plans.keySet())
            if (!expiredPlans.contains(day)) data.readPlan(day);
        if (!plans.isEmpty()) {
            var index = new java.util.TreeMap<>(data.plans);
            update(index, plans);
            write(Paths.PLANS, PlanIndex.write(index));
        }
        var closedIndex = updatedClosedIndex();
        if (closedIndex != null) write(Paths.CLOSED, ClosedIndex.write(closedIndex));
        histories.forEach((id, entries) -> write(Paths.triggerHistory(id), TriggerHistory.write(entries)));
        changed.values().forEach(task -> write(Paths.task(task), Markdown.task(task, this::title)));
        triggers.forEach((id, value) -> write(Paths.trigger(id), value == null ? null : Markdown.trigger(value)));
        if (backlog != null) write(Paths.BACKLOG, BacklogIndex.write(backlog, this::openEntry));
        if (locations != null) write(Paths.LOCATIONS, Markdown.locations(locations));
        plans.forEach((date, ids) -> write(Paths.plan(date), ids.isEmpty() ? null
                : Markdown.index(VaultData.PLAN_HEADING, ids, this::title)));
        results.forEach((date, entries) -> write(Paths.results(date), entries.isEmpty() ? null
                : ResultsIndex.write(entries)));
        journal.commit(writes);
        data.tasks.putAll(changed);
        for (Task task : changed.values()) {
            var entry = BacklogIndex.Entry.from(task);
            if (entry == null) data.openIndex.remove(task.id());
            else data.openIndex.put(task.id(), entry);
        }
        if (closedIndex != null) data.setClosedIndex(closedIndex);
        data.histories.putAll(histories);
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

    private Map<UUID, ClosedIndex.Entry> updatedClosedIndex() {
        Map<UUID, ClosedIndex.Entry> updated = null;
        var repeatChanges = new HashMap<UUID, Map<UUID, ClosedIndex.Entry>>();
        for (Task task : changed.values()) {
            UUID id = task.id();
            var before = (updated == null ? data.closedIndex : updated).get(id);
            var after = task.indexOnClose() ? ClosedIndex.Entry.from(task) : null;
            if (before != null && after != null && before.matches(task)) continue;
            var original = data.tasks.get(id);
            // An evicted repeat is added again only on closure or on an explicit opt-in.
            if (before == null && (after == null || original != null && original.status() != Task.Status.OPEN
                    && original.indexOnClose() && task.trigger() != null)) continue;
            if (updated == null) updated = new LinkedHashMap<>(data.closedIndex);

            if (task.trigger() != null) {
                var repeats = repeatChanges.computeIfAbsent(task.trigger(),
                        trigger -> new LinkedHashMap<>(data.recentByTrigger.getOrDefault(trigger, Map.of())));
                if (after == null) {
                    repeats.remove(id);
                } else if (before != null) {
                    repeats.put(id, after);
                } else {
                    var evicted = ClosedIndex.addRepeat(repeats, after);
                    if (evicted != null) updated.remove(evicted.id());
                }
            }

            if (after == null) updated.remove(id);
            else updated.put(id, after);
        }
        return updated;
    }

    private void write(String path, String value) {
        String previous = data.raw.get(path);
        if (!Objects.equals(previous, value)) writes.add(new Journal.Change(path, previous, value));
    }

    private static <T> void update(Map<LocalDate, List<T>> target, Map<LocalDate, List<T>> values) {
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
        return changed.containsKey(id) || data.openIndex.containsKey(id) || data.tasks.containsKey(id)
                || data.hasTaskFile(id);
    }

    private BacklogIndex.Entry openEntry(UUID id) {
        Task updated = changed.get(id);
        return updated == null ? data.openIndex.get(id) : BacklogIndex.Entry.from(updated);
    }

    private Task withEditHistory(Task old, Task updated, OffsetDateTime now) throws IOException {
        updated = updated.recordChange(now, "Заголовок изменён", old.title(), updated.title())
                .recordChange(now, "Детали реализации изменены", old.details(), updated.details())
                .recordChange(now, "Мотивация изменена", old.motivation(), updated.motivation())
                .recordChange(now, "Срок «Сделать до» изменён", old.due(), updated.due())
                .recordChange(now, "Местоположение изменено", old.location(), updated.location())
                .recordChange(now, "Добавление в поиск после закрытия", yesNo(old.indexOnClose()), yesNo(updated.indexOnClose()))
                .recordChange(now, "Триггер изменён", old.trigger(), updated.trigger());
        return withLinkHistory(old, updated, now);
    }

    private static String yesNo(boolean value) {
        return value ? "Да" : "Нет";
    }

    private Task withLinkHistory(Task old, Task updated, OffsetDateTime now) throws IOException {
        for (var relation : Task.Relation.values()) {
            var before = old.linked(relation);
            var after = updated.linked(relation);
            if (!before.equals(after)) {
                updated = updated.comment(now, Task.changeText("Связи «" + relation.label + "» изменены",
                        linkNames(before), linkNames(after)));
            }
        }
        return updated;
    }

    private String linkNames(List<UUID> ids) throws IOException {
        var names = new ArrayList<String>();
        for (UUID id : ids) {
            if (!changed.containsKey(id)) data.loadUnindexedTask(id);
            names.add("• " + title(id));
        }
        return String.join("\n", names);
    }

    private void backlink(UUID other, Task.Relation relation, UUID id, boolean add, OffsetDateTime now) throws IOException {
        Task target = changed.get(other);
        if (target == null) target = data.loadTask(other);
        changed.put(other, withLinkHistory(target, target.relate(relation.reverse(), id, add), now));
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

    private void replaceDayResult(LocalDate date, ResultsIndex.Entry summary) throws IOException {
        var entries = dayResults(date);
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (entry.id().equals(summary.id())) {
                // Refresh the visible wiki alias the next time this day is opened.
                entries.set(i, summary.withWiki(entry.wiki()));
                return;
            }
        }
        entries.add(0, summary);
    }

    private List<ResultsIndex.Entry> dayResults(LocalDate day) throws IOException {
        data.readResults(day);
        return list(results, data.results, day);
    }

    private static <T> List<T> list(Map<LocalDate, List<T>> changes,
                                   Map<LocalDate, List<T>> existing, LocalDate date) {
        return changes.computeIfAbsent(date, key -> new ArrayList<>(existing.getOrDefault(key, List.of())));
    }
}
