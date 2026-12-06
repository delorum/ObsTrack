package ru.obstrack.core;

import java.io.IOException;
import java.util.Map;

public interface Storage {
    enum Kind { FILE, DIRECTORY }

    /** Returns null for a missing directory, and throws for a path of another type. */
    Map<String, Kind> children(String path) throws IOException;
    void mkdirs(String path) throws IOException;
    String read(String path) throws IOException;
    void write(String path, String content) throws IOException;
    void delete(String path) throws IOException;

    /** Removes the directory only if it exists and has no children. */
    void deleteEmptyDirectory(String path) throws IOException;
}
