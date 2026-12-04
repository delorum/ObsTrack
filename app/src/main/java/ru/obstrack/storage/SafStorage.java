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
    private record Entry(String id, Kind kind, String revision) {}
    private final Map<String, Map<String, Entry>> directories = new HashMap<>();
    private final ContentResolver resolver;
    private final Uri tree;
    private final Entry root;

    public SafStorage(ContentResolver resolver, Uri tree) {
        this.resolver = resolver;
        this.tree = tree;
        root = new Entry(DocumentsContract.getTreeDocumentId(tree), Kind.DIRECTORY, null);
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

    @Override public String revision(String path) throws IOException {
        var entry = resolve(path);
        return entry == null ? null : entry.revision;
    }

    @Override public String read(String path) throws IOException {
        Entry entry = resolve(path);
        if (entry == null) return null;
        if (entry.kind != Kind.FILE) throw new IOException("Ожидается файл: " + path);
        try (var stream = resolver.openInputStream(uri(entry))) {
            if (stream == null) throw new IOException("Не удалось открыть: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (FileNotFoundException e) {
            directories.remove(parent(path));
            if (resolve(path) == null) return null;
            throw new IOException("Не удалось прочитать: " + path, e);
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
        var result = new Entry(DocumentsContract.getDocumentId(document), kind, null);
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
                new String[]{COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE, COLUMN_LAST_MODIFIED, COLUMN_SIZE}, null, null, null)) {
            if (cursor == null) throw new IOException("Не удалось открыть папку: " + path);
            int modifiedColumn = cursor.getColumnIndex(COLUMN_LAST_MODIFIED);
            int sizeColumn = cursor.getColumnIndex(COLUMN_SIZE);
            while (cursor.moveToNext()) {
                String name = cursor.getString(1);
                Kind kind = MIME_TYPE_DIR.equals(cursor.getString(2)) ? Kind.DIRECTORY : Kind.FILE;
                String revision = kind == Kind.FILE
                        ? revision(cursor, modifiedColumn, sizeColumn) : null;
                if (result.put(name, new Entry(cursor.getString(0), kind, revision)) != null)
                    throw new IOException("Повторяющееся имя: " + path + "/" + name);
            }
        }
        directories.put(path, result);
        return result;
    }

    private static String revision(Cursor cursor, int modifiedColumn, int sizeColumn) {
        if (modifiedColumn < 0 || sizeColumn < 0 || cursor.isNull(modifiedColumn) || cursor.isNull(sizeColumn))
            return null;
        long modified = cursor.getLong(modifiedColumn);
        long size = cursor.getLong(sizeColumn);
        return modified > 0 && size >= 0 ? modified + ":" + size + ":" + cursor.getString(0) : null;
    }

    private Uri uri(Entry entry) { return DocumentsContract.buildDocumentUriUsingTree(tree, entry.id); }
    private static String parent(String path) { return path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : ""; }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
}
