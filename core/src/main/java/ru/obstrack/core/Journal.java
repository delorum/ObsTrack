package ru.obstrack.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Roll-forward journal. The buffer must live outside the synchronized vault. */
public final class Journal {
    public interface Buffer {
        String read() throws IOException;
        void save(String value) throws IOException;
        int progress() throws IOException;
        void progress(int value) throws IOException;
        void clear() throws IOException;
    }

    record Change(String path, String before, String after) {}
    private record Pending(List<Change> changes, List<String> directories, List<String> emptyDirectories) {}
    private final Storage storage;
    private final Buffer buffer;

    public Journal(Storage storage, Buffer buffer) {
        this.storage = storage;
        this.buffer = buffer;
    }

    public boolean recover() throws IOException {
        String value = buffer.read();
        if (value == null) return false;
        Pending pending = decode(value);
        validateScope(pending);
        int progress = buffer.progress();
        if (progress < 0 || progress > 2 * pending.changes.size())
            throw new IOException("Повреждён указатель журнала восстановления");
        int next = progress / 2;
        boolean writing = progress % 2 == 1;
        for (int i = 0; i < pending.changes.size(); i++) {
            var change = pending.changes.get(i);
            String actual = storage.read(change.path);
            if (Objects.equals(actual, change.after)) continue;
            if (i < next) throw conflict(change);
            if (writing && i == next && isInterruptedWrite(change, actual)) continue;
            requireBefore(change, actual);
        }
        apply(pending, next, writing);
        return true;
    }

    void commit(List<Change> changes, List<String> directories, List<String> emptyDirectories) throws IOException {
        if (changes.isEmpty() && directories.isEmpty() && emptyDirectories.isEmpty()) return;
        if (buffer.read() != null) throw new IOException("Сначала восстановите незавершённую запись");
        var pending = new Pending(List.copyOf(changes), List.copyOf(directories), List.copyOf(emptyDirectories));
        validateScope(pending);
        for (var change : pending.changes) requireBefore(change, storage.read(change.path));
        buffer.progress(0);
        buffer.save(encode(pending));
        apply(pending, 0, false);
    }

    void commit(List<Change> changes, List<String> directories) throws IOException {
        commit(changes, directories, List.of());
    }

    void commit(List<Change> changes) throws IOException { commit(changes, List.of()); }

    private static void validateScope(Pending pending) throws IOException {
        for (var change : pending.changes) requireTrackerPath(change.path);
        for (String folder : pending.directories) requireTrackerPath(folder);
        for (String folder : pending.emptyDirectories) requireTrackerPath(folder);
    }

    private static void requireTrackerPath(String path) throws IOException {
        if (!path.startsWith(Paths.ROOT + "/") || path.contains("/../") || path.endsWith("/..")
                || path.contains("/./") || path.endsWith("/.") || path.contains("//") || path.endsWith("/"))
            throw new IOException("Недопустимый путь в журнале Tracker: " + path);
    }

    private void apply(Pending pending, int next, boolean writing) throws IOException {
        for (String folder : pending.directories) storage.mkdirs(folder);
        for (int i = next; i < pending.changes.size(); i++) {
            var change = pending.changes.get(i);
            String actual = storage.read(change.path);
            if (!Objects.equals(actual, change.after)) {
                if (!(writing && i == next && isInterruptedWrite(change, actual))) requireBefore(change, actual);
                buffer.progress(2 * i + 1);
                if (change.after == null) storage.delete(change.path);
                else storage.write(change.path, change.after);
                if (!Objects.equals(storage.read(change.path), change.after))
                    throw new IOException("Запись не подтверждена: " + change.path);
            }
            buffer.progress(2 * i + 2);
        }
        pruneEmptyDirectories(pending);
        buffer.clear();
    }

    private void pruneEmptyDirectories(Pending pending) throws IOException {
        // Check descendants first so that removing a day can free up its parents.
        var candidates = new TreeSet<String>(Comparator.comparingInt(String::length).reversed()
                .thenComparing(Comparator.naturalOrder()));
        for (String folder : pending.emptyDirectories) {
            if (folder.equals(Paths.ARCHIVE)) candidates.add(folder);
            else addChronicleParents(candidates, folder);
        }
        for (Change change : pending.changes)
            if (change.after == null && change.path.startsWith(Paths.DAYS + "/"))
                addChronicleParents(candidates, Paths.parent(change.path));
        for (String folder : candidates) storage.deleteEmptyDirectory(folder);
    }

    private static void addChronicleParents(Set<String> candidates, String folder) {
        while (folder.startsWith(Paths.DAYS + "/") && candidates.add(folder))
            folder = Paths.parent(folder);
    }

    private static boolean isInterruptedWrite(Change change, String actual) {
        if (change.after == null || actual == null) return false;
        // A provider can truncate first, then fail mid-stream, including inside a UTF-8 character.
        String prefix = actual.endsWith("�") ? actual.substring(0, actual.length() - 1) : actual;
        return change.after.startsWith(prefix);
    }

    private static void requireBefore(Change change, String actual) throws IOException {
        if (!Objects.equals(actual, change.before)) throw conflict(change);
    }

    private static IOException conflict(Change change) {
        return new IOException("Файл изменился вне ObsTrack: " + change.path
                + ". Проверьте версии перед повторным обновлением.");
    }

    private static String encode(Pending pending) {
        var document = new JsonObject();
        var rows = new JsonArray();
        for (Change change : pending.changes) {
            var row = new JsonObject();
            row.addProperty("path", change.path);
            row.addProperty("before", change.before);
            row.addProperty("after", change.after);
            rows.add(row);
        }
        var directories = new JsonArray();
        pending.directories.forEach(directories::add);
        document.add("changes", rows);
        document.add("directories", directories);
        if (!pending.emptyDirectories.isEmpty()) {
            var emptyDirectories = new JsonArray();
            pending.emptyDirectories.forEach(emptyDirectories::add);
            document.add("emptyDirectories", emptyDirectories);
        }
        return document.toString();
    }

    private static Pending decode(String content) throws IOException {
        try {
            var document = JsonParser.parseString(content).getAsJsonObject();
            var changes = new ArrayList<Change>();
            for (JsonElement element : document.getAsJsonArray("changes")) {
                var fields = element.getAsJsonObject();
                changes.add(new Change(fields.get("path").getAsString(),
                        text(fields.get("before")), text(fields.get("after"))));
            }
            var directories = new ArrayList<String>();
            document.getAsJsonArray("directories").forEach(element -> directories.add(element.getAsString()));
            var emptyDirectories = new ArrayList<String>();
            if (document.has("emptyDirectories"))
                document.getAsJsonArray("emptyDirectories").forEach(element -> emptyDirectories.add(element.getAsString()));
            return new Pending(changes, directories, emptyDirectories);
        } catch (RuntimeException error) {
            throw new IOException("Не удалось прочитать журнал восстановления", error);
        }
    }

    private static String text(JsonElement value) { return value.isJsonNull() ? null : value.getAsString(); }
}
