package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

final class VaultData {
    static final String FORMAT = "# ObsTrack\n\nВерсия формата: 2\n";
    static final String LEGACY_FORMAT = "# ObsTrack\n\nВерсия формата: 1\n";
    static final String PLAN_HEADING = "План";
    static final List<String> DEFAULT_LOCATIONS = List.of("Квартира", "Дача", "За ноутом", "Работа");
    private static final Pattern TASK_BUCKET = Pattern.compile("[0-9a-f]{2}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    final Map<UUID, Task> tasks = new LinkedHashMap<>();
    final Map<UUID, Trigger> triggers = new LinkedHashMap<>();
    final Map<LocalDate, List<UUID>> plans = new TreeMap<>();
    final Map<LocalDate, List<ResultsIndex.Entry>> results = new TreeMap<>();
    final Map<String, String> raw = new HashMap<>();
    Map<UUID, ClosedIndex.Entry> closedIndex;
    final Map<UUID, Map<UUID, ClosedIndex.Entry>> recentByTrigger = new HashMap<>();
    final Map<UUID, BacklogIndex.Entry> openIndex = new LinkedHashMap<>();
    List<UUID> backlog;
    List<String> locations;
    final Map<UUID, List<TriggerHistory.Entry>> histories = new HashMap<>();
    private final Storage store;
    private List<String> obsolete;
    private final List<String> skipped = new ArrayList<>();
    private boolean legacy;

    private VaultData(Storage store) { this.store = store; }

    static VaultData loadIndexed(Storage store, Journal journal) throws IOException {
        var data = new VaultData(store);
        data.loadSettings();
        data.setClosedIndex(data.index(Paths.CLOSED, ClosedIndex::read));
        data.openIndex.putAll(data.index(Paths.BACKLOG, BacklogIndex::read));
        data.backlog = List.copyOf(data.openIndex.keySet());
        for (var entry : data.openIndex.values()) {
            if (data.closedIndex.containsKey(entry.id()))
                throw needsSync(Paths.BACKLOG, "задача также записана в Завершенные.md: " + entry.title());
            if (!data.knowsLocation(entry.location()))
                throw needsSync(Paths.BACKLOG, "неизвестное местоположение: " + entry.location());
        }
        data.loadTriggers(store);
        if (data.legacy) data.migratePlans(journal);
        for (var entry : data.openIndex.values())
            if (entry.planned() != null)
                data.plans.computeIfAbsent(entry.planned(), key -> new ArrayList<>()).add(entry.id());
        data.plans.replaceAll((day, ids) -> List.copyOf(ids));
        return data;
    }

    private void loadSettings() throws IOException {
        String format = file(store, Paths.SCHEMA, Function.identity()).replace("\r\n", "\n");
        legacy = LEGACY_FORMAT.equals(format);
        if (!legacy && !FORMAT.equals(format))
            throw invalid(Paths.SCHEMA, "неизвестная версия формата");
        locations = file(store, Paths.LOCATIONS, Markdown::locations);
        validateLocations(locations);
    }

    void setClosedIndex(Map<UUID, ClosedIndex.Entry> entries) {
        closedIndex = Map.copyOf(entries);
        recentByTrigger.clear();
        closedIndex.forEach((id, entry) -> {
            if (entry.trigger() != null)
                recentByTrigger.computeIfAbsent(entry.trigger(), trigger -> new LinkedHashMap<>()).put(id, entry);
        });
    }

    void compactClosedIndex(Journal journal) throws IOException {
        if (recentByTrigger.values().stream().noneMatch(entries -> entries.size() > ClosedIndex.RECENT_PER_TRIGGER))
            return;
        var recent = ClosedIndex.keepRecent(closedIndex.values());
        String content = ClosedIndex.write(recent);
        journal.commit(List.of(new Journal.Change(Paths.CLOSED, raw.get(Paths.CLOSED), content)));
        raw.put(Paths.CLOSED, content);
        setClosedIndex(recent);
    }

    List<TriggerHistory.Entry> history(UUID id) throws IOException {
        var cached = histories.get(id);
        if (cached != null) return cached;
        String path = Paths.triggerHistory(id);
        String content = store.read(path);
        List<TriggerHistory.Entry> entries = List.of();
        if (content != null) {
            try {
                entries = TriggerHistory.read(content);
            } catch (RuntimeException error) {
                throw needsSync(path, error.getMessage());
            }
            raw.put(path, content);
        }
        histories.put(id, entries);
        return entries;
    }

    void loadUnindexedTask(UUID id) throws IOException {
        if (!tasks.containsKey(id) && !openIndex.containsKey(id) && !closedIndex.containsKey(id)) loadTask(id);
    }

    boolean hasTaskFile(UUID id) throws IOException { return store.read(Paths.task(id)) != null; }

    Task loadTask(UUID id) throws IOException {
        var task = tasks.get(id);
        if (task != null) return task;
        var path = Paths.task(id);
        try {
            task = file(store, path, text -> Markdown.task(id, text));
            if (openIndex.containsKey(id)) {
                if (!openIndex.get(id).matches(task))
                    throw invalid(path, "задача отличается от записи в Бэклог.md");
            } else if (closedIndex.containsKey(id)) {
                if (!closedIndex.get(id).matches(task))
                    throw invalid(path, "задача отличается от записи в Завершенные.md");
            } else if (task.status() == Task.Status.OPEN) {
                throw invalid(path, "задача отсутствует в индексах");
            }
            task = withKnownLocation(task, path);
        } catch (IOException error) {
            throw withSyncHint(error);
        }
        tasks.put(id, task);
        return task;
    }

    String title(UUID id) {
        var task = tasks.get(id);
        if (task != null) return task.title();
        var open = openIndex.get(id);
        if (open != null) return open.title();
        var entry = closedIndex.get(id);
        if (entry == null) throw new IllegalArgumentException("Задача отсутствует в индексах: " + id);
        return entry.title();
    }

    void readPlan(LocalDate day) throws IOException {
        String path = Paths.plan(day);
        List<UUID> ids = readDayFile(path, text -> Markdown.index(text, PLAN_HEADING));
        var expected = plans.getOrDefault(day, List.of());
        if (ids.size() != expected.size() || !new java.util.HashSet<>(ids).containsAll(expected))
            throw needsSync(path, "состав плана отличается от дат в Бэклог.md");
        if (!ids.isEmpty()) plans.put(day, List.copyOf(ids));
    }

    List<ResultsIndex.Entry> readResults(LocalDate day) throws IOException {
        var cached = results.get(day);
        if (cached != null) return cached;
        String path = Paths.results(day);
        String content = store.read(path);
        if (content == null) {
            results.put(day, List.of());
            return List.of();
        }

        Map<UUID, ResultsIndex.Entry> parsed;
        try {
            parsed = ResultsIndex.read(content);
        } catch (RuntimeException error) {
            throw needsSync(path, error.getMessage());
        }
        var entries = new ArrayList<ResultsIndex.Entry>();
        for (var entry : parsed.values()) {
            if (entry.legacy()) {
                UUID id = entry.id();
                Task task = tasks.get(id);
                if (task == null) {
                    try {
                        task = file(store, Paths.task(id), text -> Markdown.task(id, text));
                    } catch (IOException error) {
                        throw withSyncHint(error);
                    }
                }
                if (!day.equals(task.closedOn())) throw needsSync(path, "задача закрыта в другой день: " + id);
                entry = ResultsIndex.Entry.from(task).withWiki(entry.wiki());
            }
            entries.add(entry);
        }
        var snapshot = List.copyOf(entries);
        results.put(day, snapshot);
        raw.put(path, content);
        return snapshot;
    }

    void readExpiredPlan(LocalDate day) throws IOException {
        String path = Paths.plan(day);
        if (!raw.containsKey(path)) {
            String content = store.read(path);
            if (content != null) raw.put(path, content);
        }
    }

    private List<UUID> readDayFile(String path, Function<String, List<UUID>> parse) throws IOException {
        String content = raw.get(path);
        if (content == null) content = store.read(path);
        if (content == null) return List.of();
        try {
            var ids = parse.apply(content);
            if (new LinkedHashSet<>(ids).size() != ids.size())
                throw new IllegalArgumentException("Повторяющаяся задача");
            raw.put(path, content);
            return ids;
        } catch (RuntimeException error) {
            throw needsSync(path, error.getMessage());
        }
    }

    private <T> T index(String path, Function<String, T> parse) throws IOException {
        try {
            return file(store, path, parse);
        } catch (IOException error) {
            throw withSyncHint(error);
        }
    }

    static IOException needsSync(String path, String reason) {
        return withSyncHint(invalid(path, reason));
    }

    private static IOException withSyncHint(IOException error) {
        return new IOException(error.getMessage() + ". Откройте настройки и нажмите «Синхронизация».", error);
    }

    static List<String> synchronize(Storage store, Journal journal, LocalDate today) throws IOException {
        var data = new VaultData(store);
        data.obsolete = new ArrayList<>();
        var root = data.children(store, Paths.ROOT);
        var known = java.util.Set.of("Задачи", "Триггеры", "Хроника", "Формат.md", "Местоположения.md",
                "Бэклог.md", "Завершенные.md", "Планы.md", "Состояние триггеров.md", "Архив повторов",
                "История триггеров");
        for (var child : root.entrySet())
            if (!known.contains(child.getKey())) data.skip(Paths.ROOT + "/" + child.getKey(), child.getValue());
        data.loadSettings();
        var relocated = data.loadAllTasks(store);
        data.loadTriggers(store);
        var emptyChronicle = new ArrayList<String>();
        var resultOrder = new TreeMap<LocalDate, List<UUID>>();
        data.loadDays(store, Paths.DAYS, 0, today, emptyChronicle, resultOrder);
        for (String path : List.of(Paths.PLANS, Paths.ROOT + "/Состояние триггеров.md"))
            if (root.get(path.substring(Paths.ROOT.length() + 1)) == Storage.Kind.FILE) data.obsolete.add(path);
        for (var child : data.optionalChildren(store, Paths.ARCHIVE).entrySet()) {
            String path = Paths.ARCHIVE + "/" + child.getKey();
            if (data.noteId(path, child) != null) data.obsolete.add(path);
        }
        if (root.containsKey("Архив повторов")) emptyChronicle.add(Paths.ARCHIVE);
        for (var child : data.optionalChildren(store, Paths.TRIGGER_HISTORY).entrySet()) {
            String path = Paths.TRIGGER_HISTORY + "/" + child.getKey();
            UUID id = data.noteId(path, child);
            if (id != null && !data.triggers.containsKey(id)) data.obsolete.add(path);
        }
        data.repairIndexes(journal, emptyChronicle, relocated, resultOrder);
        return data.skipped.stream().sorted().toList();
    }

    // Only manual sync lists foreign folders, so conflict copies there follow the same cleanup rule.
    private void skip(String path, Storage.Kind kind) throws IOException {
        if (obsolete == null) return;
        if (kind == Storage.Kind.FILE) {
            skipped.add(path);
            return;
        }
        var entries = children(store, path);
        if (entries.isEmpty()) skipped.add(path + "/");
        for (var child : entries.entrySet()) skip(path + "/" + child.getKey(), child.getValue());
    }

    private void repairIndexes(Journal journal, List<String> emptyChronicle, List<Task> relocated,
                               Map<LocalDate, List<UUID>> resultOrder) throws IOException {
        var changes = new LinkedHashMap<String, Journal.Change>();
        var open = new LinkedHashMap<UUID, BacklogIndex.Entry>();
        var closed = new LinkedHashMap<UUID, ClosedIndex.Entry>();
        var closedByDay = new TreeMap<LocalDate, LinkedHashSet<UUID>>();
        var triggerTasks = new HashMap<UUID, List<TriggerHistory.Entry>>();
        for (Task task : tasks.values()) {
            var entry = ClosedIndex.Entry.from(task);
            if (entry == null) {
                open.put(task.id(), BacklogIndex.Entry.from(task));
            } else {
                if (task.indexOnClose()) closed.put(task.id(), entry);
                closedByDay.computeIfAbsent(task.closedOn(), day -> new LinkedHashSet<>()).add(task.id());
            }
            if (task.trigger() != null && triggers.containsKey(task.trigger()))
                triggerTasks.computeIfAbsent(task.trigger(), id -> new ArrayList<>()).add(TriggerHistory.Entry.from(task));
            for (var relation : task.links().entrySet()) {
                for (UUID id : relation.getValue()) {
                    Task other = tasks.get(id);
                    if (other == null || !other.linked(relation.getKey().reverse()).contains(task.id()))
                        throw invalid(Paths.task(task), "отсутствует обратная связь с " + id);
                }
            }
        }
        assignPlans(plans, open, changes, false);
        String oldBacklog = store.read(Paths.BACKLOG);
        repair(changes, Paths.BACKLOG, oldBacklog, BacklogIndex.write(
                preserveOrder(tryIndex(oldBacklog, BacklogIndex::link), open.keySet()), open::get));
        String oldClosed = store.read(Paths.CLOSED);
        repair(changes, Paths.CLOSED, oldClosed, ClosedIndex.write(repairedClosedIndex(closed, oldClosed, resultOrder)));
        for (UUID id : triggers.keySet()) {
            String path = Paths.triggerHistory(id);
            var entries = TriggerHistory.latest(triggerTasks.getOrDefault(id, List.of()));
            repair(changes, path, store.read(path), TriggerHistory.write(entries));
        }
        for (Task task : relocated) {
            String path = Paths.task(task);
            repair(changes, path, raw.get(path), Markdown.task(task, this::title));
        }

        var allResultDays = new LinkedHashSet<>(resultOrder.keySet());
        allResultDays.addAll(closedByDay.keySet());
        for (LocalDate day : allResultDays) {
            var ids = preserveOrder(resultOrder.getOrDefault(day, List.of()),
                    closedByDay.getOrDefault(day, new LinkedHashSet<>()));
            var entries = ids.stream().map(id -> ResultsIndex.Entry.from(tasks.get(id))).toList();
            String path = Paths.results(day);
            repair(changes, path, raw.get(path), entries.isEmpty() ? null : ResultsIndex.write(entries));
        }
        repair(changes, Paths.SCHEMA, raw.get(Paths.SCHEMA), FORMAT);
        for (String path : obsolete) repair(changes, path, store.read(path), null);
        journal.commit(List.copyOf(changes.values()), List.of(), emptyChronicle);
    }

    // Upgrade the old aggregate index once. Leave the obsolete file for manual cleanup.
    private void migratePlans(Journal journal) throws IOException {
        var old = index(Paths.PLANS, PlanIndex::read);
        var changes = new LinkedHashMap<String, Journal.Change>();
        assignPlans(old, openIndex, changes, true);
        String content = BacklogIndex.write(backlog, openIndex::get);
        repair(changes, Paths.BACKLOG, raw.get(Paths.BACKLOG), content);
        repair(changes, Paths.SCHEMA, raw.get(Paths.SCHEMA), FORMAT);
        journal.commit(List.copyOf(changes.values()));
        raw.put(Paths.BACKLOG, content);
        raw.put(Paths.SCHEMA, FORMAT);
        raw.remove(Paths.PLANS);
        old.keySet().forEach(day -> raw.remove(Paths.plan(day)));
    }

    private void assignPlans(Map<LocalDate, List<UUID>> days, Map<UUID, BacklogIndex.Entry> open,
                             Map<String, Journal.Change> changes, boolean migrating) throws IOException {
        var duplicates = new HashMap<UUID, List<LocalDate>>();
        for (var day : days.entrySet()) {
            for (UUID id : day.getValue()) {
                var entry = open.get(id);
                if (entry == null) continue;
                if (entry.planned() == null) open.put(id, entry.withPlan(day.getKey()));
                else if (!entry.planned().equals(day.getKey()))
                    duplicates.computeIfAbsent(id, key -> new ArrayList<>(List.of(entry.planned()))).add(day.getKey());
            }
        }
        for (var duplicate : duplicates.entrySet()) {
            UUID id = duplicate.getKey();
            open.put(id, open.get(id).withPlan(lastPlannedDate(loadTask(id), duplicate.getValue())));
        }
        for (var day : days.entrySet()) {
            var date = day.getKey();
            var ids = day.getValue().stream().distinct()
                    .filter(id -> open.containsKey(id) && date.equals(open.get(id).planned())).toList();
            String path = Paths.plan(date);
            if (migrating) {
                if (ids.equals(day.getValue())) continue;
                if (!readDayFile(path, text -> Markdown.index(text, PLAN_HEADING)).equals(day.getValue()))
                    throw needsSync(path, "план изменён вне приложения");
            }
            repair(changes, path, raw.get(path), ids.isEmpty() ? null : Markdown.index(PLAN_HEADING, ids, this::title));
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

    private Map<UUID, ClosedIndex.Entry> repairedClosedIndex(Map<UUID, ClosedIndex.Entry> closed, String markdown,
                                                           Map<LocalDate, List<UUID>> resultOrder) {
        if (markdown == null) return ClosedIndex.keepRecent(closed.values());
        Map<UUID, ClosedIndex.Entry> indexed;
        try {
            indexed = ClosedIndex.read(markdown);
        } catch (RuntimeException error) {
            return ClosedIndex.keepRecent(closed.values());
        }
        var indexedTriggers = new java.util.HashSet<UUID>();
        for (var entry : indexed.values())
            if (entry.trigger() != null) indexedTriggers.add(entry.trigger());
        var retained = ClosedIndex.keepRecent(closed.values().stream().filter(entry -> entry.trigger() == null
                || !indexedTriggers.contains(entry.trigger()) || indexed.containsKey(entry.id())).toList());

        // Day files distinguish previously closed repeats from newly discovered closures.
        var seenInResults = new java.util.HashSet<UUID>();
        resultOrder.values().forEach(seenInResults::addAll);
        var newClosures = closed.values().stream().filter(entry -> indexedTriggers.contains(entry.trigger())
                && !indexed.containsKey(entry.id()) && !seenInResults.contains(entry.id()))
                .sorted(Comparator.comparing(ClosedIndex.Entry::changed).thenComparing(ClosedIndex.Entry::id)).toList();
        if (newClosures.isEmpty()) return retained;
        var repeats = new HashMap<UUID, Map<UUID, ClosedIndex.Entry>>();
        for (var entry : retained.values())
            if (entry.trigger() != null)
                repeats.computeIfAbsent(entry.trigger(), trigger -> new LinkedHashMap<>()).put(entry.id(), entry);
        for (var entry : newClosures) {
            var evicted = ClosedIndex.addRepeat(repeats.computeIfAbsent(entry.trigger(), trigger -> new LinkedHashMap<>()),
                    entry);
            if (evicted != null) retained.remove(evicted.id());
            retained.put(entry.id(), entry);
        }
        return retained;
    }

    private static void repair(Map<String, Journal.Change> changes, String path, String before, String after) {
        if (!java.util.Objects.equals(before, after)) changes.put(path, new Journal.Change(path, before, after));
    }

    private static List<UUID> preserveOrder(List<UUID> present, java.util.Set<UUID> expected) {
        var ordered = new LinkedHashSet<UUID>();
        for (UUID id : present) if (expected.contains(id)) ordered.add(id);
        ordered.addAll(expected);
        return List.copyOf(ordered);
    }

    private static List<UUID> tryIndex(String content, Function<String, UUID> link) {
        if (content == null) return List.of();
        // Keep valid rows and their order even if the derived file has broken rows.
        var ids = new java.util.ArrayList<UUID>();
        for (String line : content.split("\\R")) {
            if (!line.startsWith("- ")) continue;
            try {
                ids.add(link.apply(line.substring(2)));
            } catch (IllegalArgumentException ignored) {
                // A malformed index row cannot identify a task.
            }
        }
        return ids;
    }

    static void validateLocations(List<String> values) throws IOException {
        if (values.stream().anyMatch(value ->
                value.isBlank() || value.equals(Task.NO_LOCATION_LABEL) || !value.equals(value.strip()) || value.contains("\n") || value.contains("\r"))
                || values.stream().distinct().count() != values.size())
            throw invalid(Paths.LOCATIONS, "укажите уникальные местоположения. «Любое» зарезервировано");
    }

    private List<Task> loadAllTasks(Storage store) throws IOException {
        var relocated = new ArrayList<Task>();
        for (var bucket : optionalChildren(store, Paths.TASKS).entrySet()) {
            String base = Paths.TASKS + "/" + bucket.getKey();
            if (bucket.getValue() != Storage.Kind.DIRECTORY || !TASK_BUCKET.matcher(bucket.getKey()).matches()) {
                skip(base, bucket.getValue());
                continue;
            }
            for (var child : children(store, base).entrySet()) {
                String path = base + "/" + child.getKey();
                UUID id = noteId(path, child);
                if (id == null) continue;
                Task original = file(store, path, text -> Markdown.task(id, text));
                if (!path.equals(Paths.task(original))) throw invalid(path, "неверный путь задачи");
                Task task = withKnownLocation(original, path);
                if (task != original) relocated.add(task);
                tasks.put(id, task);
            }
        }
        return relocated;
    }

    boolean knowsLocation(String location) { return location.isEmpty() || locations.contains(location); }

    private Task withKnownLocation(Task task, String path) throws IOException {
        if (knowsLocation(task.location())) return task;
        if (task.status() == Task.Status.OPEN || closedIndex != null && closedIndex.containsKey(task.id()))
            throw invalid(path, "неизвестное местоположение");
        // An older repeat can still reference a location removed after it left the index.
        return task.edit(task.title(), task.details(), task.motivation(), task.due(), task.indexOnClose(), Task.NO_LOCATION,
                task.comments(), task.links());
    }

    private void loadTriggers(Storage store) throws IOException {
        for (var child : optionalChildren(store, Paths.TRIGGERS).entrySet()) {
            String path = Paths.TRIGGERS + "/" + child.getKey();
            UUID id = noteId(path, child);
            if (id == null) continue;
            Trigger trigger = file(store, path, text -> Markdown.trigger(id, text));
            if (!knowsLocation(trigger.location())) throw invalid(path, "неизвестное местоположение");
            triggers.put(id, trigger);
        }
    }

    private void loadDays(Storage store, String parent, int level, LocalDate today,
                          List<String> emptyChronicle, Map<LocalDate, List<UUID>> resultOrder) throws IOException {
        String[] parts = {"[0-9]{4}", "[1-4]", "(0[1-9]|1[0-2])-[а-я]+", "[0-9]{4}-[0-9]{1,2}-неделя"};
        var entries = optionalChildren(store, parent);
        if (level > 0 && entries.isEmpty()) emptyChronicle.add(parent);
        for (var child : entries.entrySet()) {
            String name = child.getKey();
            String path = parent + "/" + name;
            if (child.getValue() != Storage.Kind.DIRECTORY
                    || !(level < parts.length ? name.matches(parts[level]) : DATE.matcher(name).matches())) {
                skip(path, child.getValue());
                continue;
            }
            if (level < parts.length) {
                loadDays(store, path, level + 1, today, emptyChronicle, resultOrder);
            } else {
                LocalDate date;
                try {
                    date = LocalDate.parse(name);
                } catch (RuntimeException e) {
                    throw invalid(path, "неверная дата");
                }
                if (!Paths.plan(date).startsWith(path + "/")) throw invalid(path, "дата в неверной папке");
                scanDay(store, path, date, today, emptyChronicle, resultOrder);
            }
        }
    }

    private void scanDay(Storage store, String parent, LocalDate date, LocalDate today,
                         List<String> emptyChronicle, Map<LocalDate, List<UUID>> resultOrder) throws IOException {
        var entries = children(store, parent);
        if (entries.isEmpty()) emptyChronicle.add(parent);
        for (var child : entries.entrySet()) {
            String path = parent + "/" + child.getKey();
            if (child.getValue() != Storage.Kind.FILE) {
                skip(path, child.getValue());
                continue;
            }
            switch (child.getKey()) {
                case "План.md" -> {
                    if (date.isBefore(today)) plans.put(date, file(store, path, text -> List.<UUID>of()));
                    else plans.put(date, file(store, path, text -> Markdown.index(text, PLAN_HEADING)));
                }
                case "Итоги.md" -> resultOrder.put(date, file(store, path, text -> tryIndex(text, ResultsIndex::link)));
                default -> skip(path, child.getValue());
            }
        }
    }

    private UUID noteId(String path, Map.Entry<String, Storage.Kind> child) throws IOException {
        String name = child.getKey();
        if (child.getValue() == Storage.Kind.FILE && name.length() == 39 && name.endsWith(".md")) {
            try {
                UUID id = UUID.fromString(name.substring(0, 36));
                if (name.equals(id + ".md")) return id;
            } catch (IllegalArgumentException ignored) {
                // A user note can have the same filename length as a task.
            }
        }
        skip(path, child.getValue());
        return null;
    }

    static Map<String, Storage.Kind> trackedChildren(Storage store, String path) throws IOException {
        return trackedChildren(store, path, null);
    }

    private static Map<String, Storage.Kind> trackedChildren(Storage store, String path, List<String> cleanup) throws IOException {
        var entries = store.children(path);
        if (entries != null && cleanup != null) {
            for (var child : entries.entrySet()) {
                String name = child.getKey();
                if (name.contains("/") || name.equals("..") || name.equals("."))
                    throw invalid(path, "недопустимое имя файла");
                if (isConflictCopy(child)) cleanup.add(path + "/" + name);
            }
        }
        if (entries == null || entries.entrySet().stream().noneMatch(VaultData::isConflictCopy)) return entries;
        var filtered = new LinkedHashMap<>(entries);
        filtered.entrySet().removeIf(VaultData::isConflictCopy);
        return filtered;
    }

    private static boolean isConflictCopy(Map.Entry<String, Storage.Kind> child) {
        return child.getValue() == Storage.Kind.FILE
                && child.getKey().toLowerCase(java.util.Locale.ROOT).contains("sync-conflict");
    }

    private Map<String, Storage.Kind> optionalChildren(Storage store, String path) throws IOException {
        var result = trackedChildren(store, path, obsolete);
        return result == null ? Map.of() : result;
    }

    private Map<String, Storage.Kind> children(Storage store, String path) throws IOException {
        var result = trackedChildren(store, path, obsolete);
        if (result == null) throw invalid(path, "папка исчезла во время чтения");
        return result;
    }

    private <T> T file(Storage store, String path, Function<String, T> parse) throws IOException {
        String content = store.read(path);
        if (content == null) throw invalid(path, "файл отсутствует");
        try {
            T value = parse.apply(content);
            raw.put(path, content);
            return value;
        } catch (RuntimeException e) {
            throw invalid(path, e.getMessage() == null ? "некорректный Markdown" : e.getMessage());
        }
    }

    static IOException invalid(String path, String reason) { return new IOException(path + ": " + reason); }
}
