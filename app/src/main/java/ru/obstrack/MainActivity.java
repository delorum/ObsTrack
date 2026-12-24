package ru.obstrack;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import ru.obstrack.core.Board;
import ru.obstrack.core.Board.Card;
import ru.obstrack.core.CalendarCounts;
import ru.obstrack.core.Task;
import ru.obstrack.core.TrackRepository;
import ru.obstrack.core.Trigger;
import ru.obstrack.core.TriggerHistory;
import ru.obstrack.storage.RecoveryBuffer;
import ru.obstrack.storage.SafStorage;
import ru.obstrack.ui.BoardScreen;
import ru.obstrack.ui.Settings;
import ru.obstrack.ui.TaskEditor;
import ru.obstrack.ui.TriggerEditor;

public final class MainActivity extends AppCompatActivity implements BoardScreen.Actions {
    private static final int EXPIRATION_BATCH = 25;
    private static final String VAULT = "vault_tree";
    private enum Page { BOARD, SETTINGS, TASK, TRIGGER }
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final ExecutorService calendar = Executors.newSingleThreadExecutor();
    private final ExecutorService search = Executors.newSingleThreadExecutor();
    private record Editor(Page page, View view, Runnable onReturn) {}
    private final ArrayDeque<Editor> editors = new ArrayDeque<>();
    private FrameLayout shell;
    private View loading;
    private BoardScreen screen;
    private Board board;
    private Uri vault;
    private volatile TrackRepository repository;
    private Page page = Page.SETTINGS;
    private boolean busy;
    private LocalDate processedDate;
    private boolean processingExpirations;

    private final androidx.activity.result.ActivityResultLauncher<Uri> picker =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), selected -> {
                if (selected == null) return;
                try {
                    getContentResolver().takePersistableUriPermission(selected,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    load(selected, false);
                } catch (RuntimeException error) {
                    showError(error);
                }
            });

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        shell = new FrameLayout(this);
        shell.setBackgroundColor(0xff1e232a);
        ViewCompat.setOnApplyWindowInsetsListener(shell, (view, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            return insets;
        });
        setContentView(shell);
        screen = new BoardScreen(this, this, search);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (busy) return;
                switch (page) {
                    case TASK, TRIGGER -> closeEditor();
                    case SETTINGS -> { if (board != null) showBoard(); else finish(); }
                    case BOARD -> finish();
                }
            }
        });
        String previous = getPreferences(MODE_PRIVATE).getString(VAULT, null);
        settings();
        if (previous != null) load(Uri.parse(previous), false);
    }

    @Override protected void onResume() {
        super.onResume();
        if (board != null && page == Page.BOARD && !LocalDate.now().equals(processedDate)) load(vault, false);
    }

    @Override protected void onDestroy() {
        screen.dispose();
        search.shutdownNow();
        calendar.shutdownNow();
        super.onDestroy();
    }

    @Override public void settings() {
        if (busy || processingExpirations) return;
        String folder = vault == null ? null : DocumentsContract.getTreeDocumentId(vault);
        show(Page.SETTINGS, Settings.create(this, folder, board, this::showBoard,
                () -> picker.launch(vault), () -> load(vault, false, true),
                values -> mutate(repo -> repo.locations(values), this::settings), this::editTrigger));
    }

    @Override public void refresh() {
        if (!busy && vault != null) load(vault, true);
    }

    private void load(Uri selected, boolean returnToday) {
        load(selected, returnToday, false);
    }

    private void load(Uri selected, boolean returnToday, boolean synchronize) {
        if (busy || selected == null || processingExpirations) return;
        boolean sameVault = selected.equals(vault);
        setBusy(true);
        var now = OffsetDateTime.now();
        IO.execute(() -> {
            try {
                var store = new SafStorage(getContentResolver(), selected);
                var next = new TrackRepository(store, new RecoveryBuffer(getFilesDir(), selected.toString()));
                List<String> skipped;
                if (synchronize) skipped = next.synchronize(now.toLocalDate());
                else {
                    next.open();
                    skipped = List.of();
                }
                int pending = next.pendingExpirations(now.toLocalDate());
                var changes = pending > EXPIRATION_BATCH ? null : next.refresh(now);
                var snapshot = next.board(now.toLocalDate());
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    repository = next;
                    vault = selected;
                    getPreferences(MODE_PRIVATE).edit().putString(VAULT, selected.toString()).apply();
                    processedDate = now.toLocalDate();
                    if (!sameVault) {
                        screen.dispose();
                        screen = new BoardScreen(this, this, search);
                    }
                    setBusy(false);
                    board = snapshot;
                    screen.board(snapshot, returnToday);
                    showBoard();
                    if (changes != null) notifyRefresh(changes);
                    else processExpirations(next, now, pending, 0, 0);
                    if (synchronize) showSyncResult(skipped);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    setBusy(false);
                    if (sameVault || board == null) {
                        vault = selected;
                        getPreferences(MODE_PRIVATE).edit().putString(VAULT, selected.toString()).apply();
                        repository = null;
                        board = null;
                        settings();
                    }
                    showError(error);
                });
            }
        });
    }

    private void processExpirations(TrackRepository repo, OffsetDateTime now, int pending, int cancelled, int added) {
        processingExpirations = true;
        screen.expirationProgress(pending);
        IO.execute(() -> {
            try {
                var changes = repo.refresh(now, EXPIRATION_BATCH);
                int remaining = repo.pendingExpirations(now.toLocalDate());
                var snapshot = repo.board(LocalDate.now());
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    publish(snapshot);
                    if (remaining > 0) {
                        processExpirations(repo, now, remaining, cancelled + changes.cancelled(), added + changes.added());
                    } else {
                        finishExpirations();
                        notifyRefresh(new TrackRepository.Refresh(cancelled + changes.cancelled(), added + changes.added()));
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    finishExpirations();
                    showError(error);
                });
            }
        });
    }

    private void finishExpirations() {
        processingExpirations = false;
        screen.expirationProgress(0);
    }

    @Override public void edit(Card card, LocalDate openedDay) {
        if (busy || board == null) return;
        if (card == null) {
            openEditor(null, openedDay);
        } else {
            openTask(card.id(), openedDay);
        }
    }

    private void openTask(UUID id, LocalDate openedDay) {
        mutate(repo -> repo.taskForEditor(id), () -> openEditor(board.task(id), openedDay));
    }

    private void openEditor(Task task, LocalDate openedDay) {
        LocalDate today = LocalDate.now();
        LocalDate planned = null;
        if (task == null) {
            if (openedDay != null && !openedDay.isBefore(today)) planned = openedDay;
        } else if (task.status() == Task.Status.OPEN) {
            planned = board.preferredPlan(task.id(), openedDay, today);
        }
        var editor = new TaskEditor(this, board, task, planned, this, this::closeEditor,
                id -> openTask(id, openedDay), this::openSourceTrigger,
                (original, updated, oldDate, newDate) -> mutate(
                        repo -> repo.save(original, updated, oldDate, newDate, OffsetDateTime.now()), this::closeEditor));
        pushEditor(new Editor(Page.TASK, editor.view(), () -> editor.updateBoard(board)));
    }

    private void pushEditor(Editor editor) {
        editors.addLast(editor);
        show(editor.page(), editor.view());
    }

    private void closeEditor() {
        if (busy) return;
        var closed = editors.removeLast();
        var previous = editors.peekLast();
        if (previous != null) {
            show(previous.page(), previous.view());
            previous.onReturn().run();
        } else if (closed.page() == Page.TRIGGER) {
            settings();
        } else {
            showBoard();
        }
    }

    private void openSourceTrigger(UUID id) {
        board.triggers.stream().filter(trigger -> trigger.id().equals(id)).findFirst().ifPresent(this::editTrigger);
    }

    private void editTrigger(Trigger trigger) {
        if (busy || board == null) return;
        if (trigger == null) {
            showTrigger(null, List.of());
        } else {
            loadTriggerHistory(trigger.id(), entries -> showTrigger(trigger, entries));
        }
    }

    private void loadTriggerHistory(UUID id, Consumer<List<TriggerHistory.Entry>> complete) {
        var history = new ArrayList<TriggerHistory.Entry>();
        mutate(repo -> history.addAll(repo.triggerHistory(id)), () -> complete.accept(history));
    }

    private void showTrigger(Trigger trigger, List<TriggerHistory.Entry> history) {
        var editor = new TriggerEditor(this, trigger, board.locations, history, this::closeEditor,
                id -> openTask(id, null),
                value -> mutate(repo -> repo.saveTrigger(value, OffsetDateTime.now()), this::closeEditor),
                id -> mutate(repo -> repo.deleteTrigger(id), this::closeEditor));
        pushEditor(new Editor(Page.TRIGGER, editor.view(), () -> {
            if (trigger != null) loadTriggerHistory(trigger.id(), editor::updateHistory);
        }));
    }

    @Override public void status(UUID id, Task.Status status) {
        var now = OffsetDateTime.now();
        mutate(repo -> repo.status(id, status, now.toLocalDate(), now), null);
    }

    @Override public void schedule(Card task, LocalDate date, boolean add) {
        mutate(repo -> repo.schedule(task.id(), date, add, OffsetDateTime.now()), () ->
                Toast.makeText(this, add ? "В плане на " + date : "Убрано из плана", Toast.LENGTH_SHORT).show());
    }

    @Override public void reschedule(Card task, LocalDate from, LocalDate to) {
        mutate(repo -> repo.reschedule(task.id(), from, to, OffsetDateTime.now()), () ->
                Toast.makeText(this, "В плане на " + to, Toast.LENGTH_SHORT).show());
    }

    @Override public Runnable loadMonth(YearMonth month, LocalDate today,
                                        BiConsumer<LocalDate, CalendarCounts.DayCounts> receive) {
        Uri selected = vault;
        if (selected == null) return () -> {};
        var job = calendar.submit(() -> {
            var reader = new CalendarCounts(new SafStorage(getContentResolver(), selected));
            for (int day = 1; day <= month.lengthOfMonth(); day++) {
                if (Thread.currentThread().isInterrupted()) return;
                LocalDate date = month.atDay(day);
                try {
                    var counts = reader.read(date, today);
                    if (Thread.currentThread().isInterrupted()) return;
                    runOnUiThread(() -> {
                        if (!isDestroyed() && selected.equals(vault)) receive.accept(date, counts);
                    });
                } catch (Exception error) {
                    if (Thread.currentThread().isInterrupted()) return;
                    android.util.Log.w("ObsTrack", "Не удалось прочитать счётчики за " + date, error);
                }
            }
        });
        return () -> job.cancel(true);
    }

    @Override public void openDay(LocalDate date) {
        if (date != null) mutate(repo -> repo.openDay(date, LocalDate.now()), null);
    }

    @Override public void move(Card task, Card target, LocalDate date) {
        mutate(repo -> repo.move(task.id(), target == null ? null : target.id(), date), null);
    }

    private interface Edit { void run(TrackRepository repo) throws Exception; }

    private void mutate(Edit edit, Runnable complete) {
        if (busy || repository == null) return;
        setBusy(true);
        var repo = repository;
        IO.execute(() -> {
            try {
                edit.run(repo);
                var snapshot = repo.board(LocalDate.now());
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    setBusy(false);
                    publish(snapshot);
                    if (complete != null) complete.run();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    setBusy(false);
                    screen.restoreRows();
                    showError(error);
                });
            }
        });
    }

    private void showBoard() {
        if (busy) return;
        if (board == null) {
            settings();
            return;
        }
        show(Page.BOARD, screen.view());
        openDay(screen.visibleDay());
    }

    private void show(Page next, View view) {
        page = next;
        if (view.getParent() == shell) return;
        shell.removeAllViews();
        shell.addView(view, new FrameLayout.LayoutParams(-1, -1));
        ViewCompat.requestApplyInsets(shell);
    }

    private void setBusy(boolean value) {
        busy = value;
        screen.busy(value);
        if (value) {
            var overlay = new FrameLayout(this);
            overlay.setClickable(true);
            overlay.setBackgroundColor(0x331e232a);
            var indicator = new android.widget.ProgressBar(this);
            indicator.setContentDescription("Загрузка");
            int size = Math.round(getResources().getDisplayMetrics().density * 32);
            overlay.addView(indicator, new FrameLayout.LayoutParams(size, size, android.view.Gravity.CENTER));
            loading = overlay;
            shell.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        } else if (loading != null) {
            shell.removeView(loading);
            loading = null;
        }
    }

    private void publish(Board snapshot) {
        board = snapshot;
        screen.board(snapshot, false);
    }

    private void notifyRefresh(TrackRepository.Refresh changes) {
        if (changes.cancelled() == 0 && changes.added() == 0) return;
        String message = changes.cancelled() == 0 ? "" : "Отменено по сроку: " + changes.cancelled();
        if (changes.added() > 0) message += (message.isEmpty() ? "" : " · ") + "Добавлено: " + changes.added();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showSyncResult(List<String> skipped) {
        if (skipped.isEmpty()) {
            Toast.makeText(this, "Синхронизация завершена", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Синхронизация завершена")
                .setMessage("Пропущено без изменений: " + skipped.size() + "\n\n" + String.join("\n\n", skipped))
                .setPositiveButton("ОК", null).show();
    }

    private void showError(Throwable error) {
        android.util.Log.e("ObsTrack", "Не удалось выполнить операцию", error);
        var dialog = new AlertDialog.Builder(this).setTitle("ObsTrack")
                .setMessage(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage())
                .setPositiveButton("ОК", null);
        if (vault != null) dialog.setNeutralButton("Обновить", (d, button) -> refresh());
        dialog.show();
    }
}
