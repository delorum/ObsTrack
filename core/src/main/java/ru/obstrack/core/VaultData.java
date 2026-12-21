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
    static final String FORMAT = "# ObsTrack\n\nВерсия формата: 1\n";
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

    private VaultData(Storage store) { this.store = store; }

    static VaultData loadIndexed(Storage store) throws IOException {
        var data = new VaultData(store);
        data.loadSettings();
        data.plans.putAll(data.index(Paths.PLANS, PlanIndex::read));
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
        return data;
    }

    private void loadSettings() throws IOException {
        if (!FORMAT.equals(file(store, Paths.SCHEMA, Function.identity()).replace("\r\n", "\n")))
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
        if (!ids.equals(plans.getOrDefault(day, List.of())))
            throw needsSync(path, "план отличается от записи в Планы.md");
        for (UUID id : ids) loadUnindexedTask(id);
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

    static void synchronize(Storage store, Journal journal, LocalDate today) throws IOException {
        var data = new VaultData(store);
        var root = children(store, Paths.ROOT);
        var known = java.util.Set.of("Задачи", "Триггеры", "Хроника", "Формат.md", "Местоположения.md",
                "Бэклог.md", "Завершенные.md", "Планы.md", "Состояние триггеров.md", "Архив повторов",
                "История триггеров");
        for (String child : root.keySet())
            if (!known.contains(child)) throw invalid(Paths.ROOT + "/" + child, "неизвестный файл или папка");
        data.loadSettings();
        var relocated = data.loadAllTasks(store);
        data.loadTriggers(store);
        var emptyChronicle = new ArrayList<String>();
        var resultOrder = new TreeMap<LocalDate, List<UUID>>();
        data.loadDays(store, Paths.DAYS, 0, today, emptyChronicle, resultOrder);
        data.repairIndexes(journal, emptyChronicle, relocated, resultOrder);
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
        var activePlans = new TreeMap<LocalDate, List<UUID>>();
        for (var entry : plans.entrySet()) {
            var day = entry.getKey();
            var ids = List.copyOf(new LinkedHashSet<>(entry.getValue().stream().filter(tasks::containsKey).collect(java.util.stream.Collectors.toList())));
            if (!ids.isEmpty()) activePlans.put(day, ids);
            String path = Paths.plan(day);
            repair(changes, path, raw.get(path), ids.isEmpty() ? null : Markdown.index(PLAN_HEADING, ids, this::title));
        }
        repair(changes, Paths.PLANS, store.read(Paths.PLANS), PlanIndex.write(activePlans));
        journal.commit(List.copyOf(changes.values()), List.of(), emptyChronicle);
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
            if (bucket.getValue() != Storage.Kind.DIRECTORY || !TASK_BUCKET.matcher(bucket.getKey()).matches())
                throw invalid(base, "ожидается папка задач");
            for (var child : children(store, base).entrySet()) {
                String path = base + "/" + child.getKey();
                UUID id = noteId(path, child);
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
            if (child.getValue() != Storage.Kind.DIRECTORY) throw invalid(path, "ожидается папка хроники");
            if (level < parts.length) {
                if (!name.matches(parts[level])) throw invalid(path, "неверное имя папки хроники");
                loadDays(store, path, level + 1, today, emptyChronicle, resultOrder);
            } else {
                LocalDate date;
                try {
                    if (!DATE.matcher(name).matches()) throw new IllegalArgumentException(name);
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
            if (child.getValue() != Storage.Kind.FILE) throw invalid(path, "ожидается Markdown-файл");
            switch (child.getKey()) {
                case "План.md" -> {
                    if (date.isBefore(today)) plans.put(date, file(store, path, text -> List.<UUID>of()));
                    else plans.put(date, file(store, path, text -> Markdown.index(text, PLAN_HEADING)));
                }
                case "Итоги.md" -> resultOrder.put(date, file(store, path, text -> tryIndex(text, ResultsIndex::link)));
                default -> throw invalid(path, "неизвестный файл");
            }
        }
    }

    private static UUID noteId(String path, Map.Entry<String, Storage.Kind> child) throws IOException {
        String name = child.getKey();
        try {
            if (child.getValue() != Storage.Kind.FILE || !name.endsWith(".md"))
                throw new IllegalArgumentException();
            UUID id = UUID.fromString(name.substring(0, name.length() - 3));
            if (!name.equals(id + ".md")) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException e) {
            throw invalid(path, "ожидается Markdown-файл с UUID");
        }
    }

    static Map<String, Storage.Kind> trackedChildren(Storage store, String path) throws IOException {
        var entries = store.children(path);
        if (entries == null || entries.entrySet().stream().noneMatch(VaultData::isConflictCopy)) return entries;
        var filtered = new LinkedHashMap<>(entries);
        filtered.entrySet().removeIf(VaultData::isConflictCopy);
        return filtered;
    }

    private static boolean isConflictCopy(Map.Entry<String, Storage.Kind> child) {
        return child.getValue() == Storage.Kind.FILE
                && child.getKey().toLowerCase(java.util.Locale.ROOT).contains("sync-conflict");
    }

    private static Map<String, Storage.Kind> optionalChildren(Storage store, String path) throws IOException {
        var result = trackedChildren(store, path);
        return result == null ? Map.of() : result;
    }

    private static Map<String, Storage.Kind> children(Storage store, String path) throws IOException {
        var result = trackedChildren(store, path);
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
