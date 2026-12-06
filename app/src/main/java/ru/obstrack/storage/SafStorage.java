package ru.obstrack.storage;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import ru.obstrack.core.Storage;

import static android.provider.DocumentsContract.Document.*;

/** Document-tree access. Directory listings are cached for the lifetime of a repository load. */
public final class SafStorage implements Storage {
    private static final String EXTERNAL_STORAGE = "com.android.externalstorage.documents";

    private record Entry(String id, Kind kind) {}
    private final Map<String, Map<String, Entry>> directories = new HashMap<>();
    private final ContentResolver resolver;
    private final Uri tree;
    private final Entry root;

    public SafStorage(ContentResolver resolver, Uri tree) {
        this.resolver = resolver;
        this.tree = tree;
        root = new Entry(DocumentsContract.getTreeDocumentId(tree), Kind.DIRECTORY);
    }

    @Override public Map<String, Kind> children(String path) throws IOException {
        var entry = resolve(path);
        if (entry == null) return null;
        var entries = list(path, entry);
        var result = new LinkedHashMap<String, Kind>();
        entries.forEach((name, child) -> result.put(name, child.kind));
        return result;
    }

    @Override public void mkdirs(String path) throws IOException { directory(path); }

    @Override public String read(String path) throws IOException {
        if (EXTERNAL_STORAGE.equals(tree.getAuthority()) && root.id.contains(":")) {
            // Android's external-storage provider uses volume:relative/path as its document ID.
            String id = root.id + (root.id.endsWith(":") ? "" : "/") + path;
            try {
                return readDocument(DocumentsContract.buildDocumentUriUsingTree(tree, id), path);
            } catch (FileNotFoundException | IllegalArgumentException missing) {
                // The provider may reject a missing document ID before opening it.
            }
        }
        Entry entry = resolve(path);
        if (entry == null) return null;
        if (entry.kind != Kind.FILE) throw new IOException("Ожидается файл: " + path);
        try {
            return readDocument(uri(entry), path);
        } catch (FileNotFoundException e) {
            directories.remove(parent(path));
            if (resolve(path) == null) return null;
            throw new IOException("Не удалось прочитать: " + path, e);
        }
    }

    private String readDocument(Uri document, String path) throws IOException {
        try (var stream = resolver.openInputStream(document)) {
            if (stream == null) throw new IOException("Не удалось открыть: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override public void write(String path, String content) throws IOException {
        String parent = parent(path);
        Entry folder = directory(parent);
        Entry entry = resolve(path);
        if (entry == null) entry = create(parent, folder, name(path), Kind.FILE);
        if (entry.kind != Kind.FILE) throw new IOException("Ожидается файл: " + path);
        try (var stream = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor(entry, path))) {
            stream.write(content.getBytes(StandardCharsets.UTF_8));
            stream.flush();
            stream.getFD().sync();
        } catch (IOException e) {
            throw new IOException("Не удалось записать: " + path, e);
        }
    }

    @Override public void delete(String path) throws IOException {
        Entry entry = resolve(path);
        if (entry == null) return;
        if (entry.kind != Kind.FILE || !DocumentsContract.deleteDocument(resolver, uri(entry)))
            throw new IOException("Не удалось удалить: " + path);
        directories.remove(parent(path));
    }

    @Override public void deleteEmptyDirectory(String path) throws IOException {
        String base = parent(path);
        directories.remove(base);
        Entry entry = resolve(path);
        if (entry == null || entry.kind != Kind.DIRECTORY) return;
        // Check against a fresh listing, including files that ObsTrack otherwise ignores.
        directories.remove(path);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, entry.id);
        try (Cursor cursor = resolver.query(children, new String[]{COLUMN_DOCUMENT_ID}, null, null, null)) {
            if (cursor == null) throw new IOException("Не удалось открыть папку: " + path);
            if (cursor.moveToFirst() || cursor.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                    || cursor.getExtras().containsKey(DocumentsContract.EXTRA_ERROR)) return;
        }
        if (!DocumentsContract.deleteDocument(resolver, uri(entry)))
            throw new IOException("Не удалось удалить пустую папку: " + path);
        directories.remove(path);
        directories.remove(base);
    }

    private ParcelFileDescriptor descriptor(Entry entry, String path) throws IOException {
        ParcelFileDescriptor fd = resolver.openFileDescriptor(uri(entry), "rwt");
        if (fd == null) throw new IOException("Не удалось открыть для записи: " + path);
        return fd;
    }

    private Entry directory(String path) throws IOException {
        Entry entry = resolve(path);
        if (entry != null) {
            if (entry.kind != Kind.DIRECTORY) throw new IOException("Ожидается папка: " + path);
            return entry;
        }
        String base = parent(path);
        return create(base, directory(base), name(path), Kind.DIRECTORY);
    }

    private Entry create(String parent, Entry folder, String name, Kind kind) throws IOException {
        // Recheck the latest directory contents before creating to detect synchronized additions.
        directories.remove(parent);
        if (list(parent, folder).containsKey(name))
            throw new IOException("Документ уже появился вне ObsTrack: " + parent + "/" + name);
        String markdownMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension("md");
        String mime = kind == Kind.DIRECTORY ? MIME_TYPE_DIR
                : markdownMime == null ? "application/octet-stream" : markdownMime;
        Uri document = DocumentsContract.createDocument(resolver, uri(folder), mime, name);
        if (document == null) throw new IOException("Не удалось создать: " + parent + "/" + name);
        try (Cursor cursor = resolver.query(document, new String[]{COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst() || !name.equals(cursor.getString(0))) {
                DocumentsContract.deleteDocument(resolver, document);
                throw new IOException("Провайдер изменил имя документа: " + parent + "/" + name);
            }
        }
        var result = new Entry(DocumentsContract.getDocumentId(document), kind);
        directories.get(parent).put(name, result);
        return result;
    }

    private Entry resolve(String path) throws IOException {
        if (path.isEmpty()) return root;
        String base = parent(path);
        Entry parent = resolve(base);
        if (parent == null) return null;
        return list(base, parent).get(name(path));
    }

    private Map<String, Entry> list(String path, Entry entry) throws IOException {
        if (entry.kind != Kind.DIRECTORY) throw new IOException("Ожидается папка: " + path);
        var cached = directories.get(path);
        if (cached != null) return cached;
        var result = new LinkedHashMap<String, Entry>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, entry.id);
        try (Cursor cursor = resolver.query(children,
                new String[]{COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("Не удалось открыть папку: " + path);
            while (cursor.moveToNext()) {
                String name = cursor.getString(1);
                Kind kind = MIME_TYPE_DIR.equals(cursor.getString(2)) ? Kind.DIRECTORY : Kind.FILE;
                if (result.put(name, new Entry(cursor.getString(0), kind)) != null)
                    throw new IOException("Повторяющееся имя: " + path + "/" + name);
            }
        }
        directories.put(path, result);
        return result;
    }

    private Uri uri(Entry entry) { return DocumentsContract.buildDocumentUriUsingTree(tree, entry.id); }
    private static String parent(String path) { return path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : ""; }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
}
