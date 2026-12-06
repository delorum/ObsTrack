package ru.obstrack.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

final class MemoryVault implements Storage, Journal.Buffer {
    final Map<String, String> files = new LinkedHashMap<>();
    final Map<String, Kind> entries = new LinkedHashMap<>();
    final ArrayList<String> listedDirectories = new ArrayList<>();
    final ArrayList<String> readFiles = new ArrayList<>();
    final ArrayList<String> written = new ArrayList<>();
    String failing;
    String failingDirectory;
    String payload;
    int checkpoint;

    MemoryVault() { entries.put("", Kind.DIRECTORY); }

    @Override public Map<String, Kind> children(String path) {
        listedDirectories.add(path);
        if (!entries.containsKey(path)) return null;
        var children = new LinkedHashMap<String, Kind>();
        entries.forEach((key, kind) -> {
            if (!key.isEmpty() && parent(key).equals(path)) children.put(key.substring(path.isEmpty() ? 0 : path.length() + 1), kind);
        });
        return children;
    }

    @Override public void mkdirs(String path) {
        if (entries.containsKey(path)) return;
        mkdirs(parent(path));
        entries.put(path, Kind.DIRECTORY);
    }

    @Override public String read(String path) {
        readFiles.add(path);
        return files.get(path);
    }

    @Override public void write(String path, String content) throws IOException {
        mkdirs(parent(path));
        entries.put(path, Kind.FILE);
        if (path.equals(failing)) {
            files.put(path, content.substring(0, content.length() / 2));
            throw new IOException("Сбой записи");
        }
        files.put(path, content);
        written.add(path);
    }

    @Override public void delete(String path) {
        entries.remove(path);
        files.remove(path);
        written.add(path);
    }

    @Override public void deleteEmptyDirectory(String path) throws IOException {
        if (entries.get(path) != Kind.DIRECTORY || !children(path).isEmpty()) return;
        if (path.equals(failingDirectory)) throw new IOException("Сбой удаления папки");
        entries.remove(path);
    }

    @Override public String read() { return payload; }
    @Override public void save(String value) { payload = value; }
    @Override public int progress() { return checkpoint; }
    @Override public void progress(int value) { checkpoint = value; }
    @Override public void clear() { payload = null; checkpoint = 0; }

    private static String parent(String path) { return path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : ""; }
}
