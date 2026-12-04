package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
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
    static final String BACKLOG_HEADING = "Бэклог";
    static final String PLAN_HEADING = "План";
    static final String RESULT_HEADING = "Итоги";
    static final List<String> DEFAULT_LOCATIONS = List.of(Task.ANYWHERE, "Квартира", "Дача", "За ноутом", "Работа");
    private static final Pattern TASK_BUCKET = Pattern.compile("[0-9a-f]{2}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    final Map<UUID, Task> tasks = new LinkedHashMap<>();
    final Map<UUID, Trigger> triggers = new LinkedHashMap<>();
    final Map<LocalDate, List<UUID>> plans = new TreeMap<>();
    final Map<LocalDate, List<UUID>> results = new TreeMap<>();
    final Map<String, String> raw = new HashMap<>();
    final Map<String, String> taskRevisions = new HashMap<>();
    Map<UUID, ClosedIndex.Entry> closedIndex;
    List<UUID> backlog;
    List<String> locations;

    private VaultData() {}

    static VaultData load(Storage store, VaultData previous) throws IOException {
        var data = new VaultData();
        var children = trackedChildren(store, Paths.ROOT);
        if (children == null) throw invalid(Paths.ROOT, "папка отсутствует");
        var expected = new HashMap<>(Map.of("Задачи", Storage.Kind.DIRECTORY, "Триггеры", Storage.Kind.DIRECTORY,
                "Хроника", Storage.Kind.DIRECTORY, "Бэклог.md", Storage.Kind.FILE,
                "Местоположения.md", Storage.Kind.FILE, "Формат.md", Storage.Kind.FILE));
        if (children.containsKey("Завершенные.md")) expected.put("Завершенные.md", Storage.Kind.FILE);
        if (!expected.equals(children)) {
            var extras = new LinkedHashSet<>(children.keySet());
            extras.removeAll(expected.keySet());
            var missing = new LinkedHashSet<>(expected.keySet());
            missing.removeAll(children.keySet());
            throw invalid(Paths.ROOT, "несовместимая структура. Лишнее: " + extras + "; отсутствует: " + missing
                    + ". Для остальных элементов проверьте тип файла или папки.");
        }
        if (!FORMAT.equals(data.file(store, Paths.SCHEMA, Function.identity()).replace("\r\n", "\n")))
            throw invalid(Paths.SCHEMA, "неизвестная версия формата");
        data.locations = data.file(store, Paths.LOCATIONS, Markdown::locations);
        validateLocations(data.locations);
        if (children.containsKey("Завершенные.md"))
            data.closedIndex = data.file(store, Paths.CLOSED, ClosedIndex::read);
        data.loadTasks(store, previous);
        data.loadTriggers(store);
        data.backlog = data.file(store, Paths.BACKLOG, s -> Markdown.index(s, BACKLOG_HEADING));
        data.loadDays(store, Paths.DAYS, 0);
        data.validate();
        return data;
    }

    void reconcileClosedIndex(Journal journal) throws IOException {
        var current = new LinkedHashMap<UUID, ClosedIndex.Entry>();
        for (Task task : tasks.values()) {
            var entry = ClosedIndex.Entry.from(task);
            if (entry != null) current.put(task.id(), entry);
        }
        if (!current.equals(closedIndex)) {
            String content = ClosedIndex.write(current);
            journal.commit(List.of(new Journal.Change(Paths.CLOSED, raw.get(Paths.CLOSED), content)));
            raw.put(Paths.CLOSED, content);
        }
        closedIndex = Map.copyOf(current);
    }

    static void validateLocations(List<String> values) throws IOException {
        if (!values.contains(Task.ANYWHERE) || values.stream().anyMatch(value ->
                value.isBlank() || !value.equals(value.strip()) || value.contains("\n") || value.contains("\r"))
                || values.stream().distinct().count() != values.size())
            throw invalid(Paths.LOCATIONS, "проверьте значения и сохраните «Любое»");
    }

    private void loadTasks(Storage store, VaultData previous) throws IOException {
        for (var bucket : children(store, Paths.TASKS).entrySet()) {
            String base = Paths.TASKS + "/" + bucket.getKey();
            if (bucket.getValue() != Storage.Kind.DIRECTORY || !TASK_BUCKET.matcher(bucket.getKey()).matches())
                throw invalid(base, "ожидается папка задач");
            for (var child : children(store, base).entrySet()) {
                String path = base + "/" + child.getKey();
                UUID id = noteId(path, child);
                String revision = store.revision(path);
                Task cached = previous == null ? null : previous.tasks.get(id);
                Task task;
                if (cached != null && cached.status() != Task.Status.OPEN && revision != null
                        && revision.equals(previous.taskRevisions.get(path))
                        && closedIndex != null && ClosedIndex.Entry.from(cached).equals(closedIndex.get(id))) {
                    task = cached;
                    raw.put(path, previous.raw.get(path));
                } else {
                    task = file(store, path, text -> Markdown.task(id, text));
                }
                if (revision != null) taskRevisions.put(path, revision);
                if (!path.equals(Paths.task(task))) throw invalid(path, "неверный путь задачи");
                tasks.put(task.id(), task);
            }
        }
    }

    private void loadTriggers(Storage store) throws IOException {
        for (var child : children(store, Paths.TRIGGERS).entrySet()) {
            String path = Paths.TRIGGERS + "/" + child.getKey();
            UUID id = noteId(path, child);
            triggers.put(id, file(store, path, text -> Markdown.trigger(id, text)));
        }
    }

    private void loadDays(Storage store, String parent, int level) throws IOException {
        String[] parts = {"[0-9]{4}", "[1-4]", "(0[1-9]|1[0-2])-[а-я]+", "[0-9]{4}-[0-9]{1,2}-неделя"};
        for (var child : children(store, parent).entrySet()) {
            String name = child.getKey();
            String path = parent + "/" + name;
            if (child.getValue() != Storage.Kind.DIRECTORY) throw invalid(path, "ожидается папка хроники");
            if (level < parts.length) {
                if (!name.matches(parts[level])) throw invalid(path, "неверное имя папки хроники");
                loadDays(store, path, level + 1);
            } else {
                LocalDate date;
                try {
                    if (!DATE.matcher(name).matches()) throw new IllegalArgumentException(name);
                    date = LocalDate.parse(name);
                } catch (RuntimeException e) {
                    throw invalid(path, "неверная дата");
                }
                if (!Paths.plan(date).startsWith(path + "/")) throw invalid(path, "дата в неверной папке");
                loadDay(store, path, date);
            }
        }
    }

    private void loadDay(Storage store, String parent, LocalDate date) throws IOException {
        for (var child : children(store, parent).entrySet()) {
            String path = parent + "/" + child.getKey();
            if (child.getValue() != Storage.Kind.FILE) throw invalid(path, "ожидается Markdown-файл");
            switch (child.getKey()) {
                case "План.md" -> plans.put(date, file(store, path, s -> Markdown.index(s, PLAN_HEADING)));
                case "Итоги.md" -> results.put(date, file(store, path, s -> Markdown.index(s, RESULT_HEADING)));
                default -> throw invalid(path, "неизвестный файл");
            }
        }
    }

    private void validate() throws IOException {
        var open = new LinkedHashSet<UUID>();
        var closed = new HashMap<LocalDate, LinkedHashSet<UUID>>();
        for (Task task : tasks.values()) {
            if (!locations.contains(task.location())) throw invalid(Paths.task(task), "неизвестное местоположение");
            if (task.status() == Task.Status.OPEN) open.add(task.id());
            else closed.computeIfAbsent(task.closedOn(), key -> new LinkedHashSet<>()).add(task.id());
            for (var relation : task.links().entrySet()) {
                for (UUID id : relation.getValue()) {
                    Task other = tasks.get(id);
                    if (other == null || !other.linked(relation.getKey().reverse()).contains(task.id()))
                        throw invalid(Paths.task(task), "отсутствует обратная связь с " + id);
                }
            }
        }
        for (Trigger trigger : triggers.values())
            if (!locations.contains(trigger.location())) throw invalid(Paths.trigger(trigger.id()), "неизвестное местоположение");
        if (!open.equals(new LinkedHashSet<>(backlog))) throw invalid(Paths.BACKLOG, "состав не совпадает с открытыми задачами");
        for (var entry : plans.entrySet())
            if (!tasks.keySet().containsAll(entry.getValue())) throw invalid(Paths.plan(entry.getKey()), "задача не найдена");
        for (var entry : results.entrySet()) {
            var expected = closed.remove(entry.getKey());
            if (!new LinkedHashSet<>(entry.getValue()).equals(expected == null ? java.util.Set.of() : expected))
                throw invalid(Paths.results(entry.getKey()), "состав не совпадает с закрытыми задачами");
        }
        if (!closed.isEmpty()) throw invalid(Paths.results(closed.keySet().iterator().next()), "отсутствуют итоги");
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
