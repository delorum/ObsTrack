package ru.obstrack.storage;

import android.util.AtomicFile;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

import ru.obstrack.core.Journal;

public final class RecoveryBuffer implements Journal.Buffer {
    private final AtomicFile payload;
    private final AtomicFile checkpoint;

    public RecoveryBuffer(File directory, String tree) {
        var key = UUID.nameUUIDFromBytes(tree.getBytes(StandardCharsets.UTF_8));
        payload = new AtomicFile(new File(directory, "transaction-" + key + ".json"));
        checkpoint = new AtomicFile(new File(directory, "transaction-" + key + ".progress"));
    }

    @Override public String read() throws IOException {
        if (!payload.getBaseFile().exists()) return null;
        return new String(payload.readFully(), StandardCharsets.UTF_8);
    }

    @Override public void save(String value) throws IOException { store(payload, value); }

    @Override public int progress() throws IOException {
        try {
            return Integer.parseInt(new String(checkpoint.readFully(), StandardCharsets.UTF_8));
        } catch (NumberFormatException e) {
            throw new IOException("Повреждён указатель восстановления", e);
        }
    }

    @Override public void progress(int value) throws IOException { store(checkpoint, Integer.toString(value)); }

    @Override public void clear() throws IOException {
        payload.delete();
        if (payload.getBaseFile().exists()) throw new IOException("Не удалось очистить журнал восстановления");
        checkpoint.delete();
    }

    private static void store(AtomicFile file, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        var output = file.startWrite();
        try {
            output.write(bytes);
            output.getFD().sync();
        } catch (IOException e) {
            file.failWrite(output);
            throw e;
        }
        file.finishWrite(output);
        if (!Arrays.equals(file.readFully(), bytes)) throw new IOException("Не удалось обновить журнал восстановления");
    }
}
