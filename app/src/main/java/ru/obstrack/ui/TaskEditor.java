package ru.obstrack.ui;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.switchmaterial.SwitchMaterial;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.Board;
import ru.obstrack.core.Task;

public final class TaskEditor {
    public interface Save { void save(Task original, Task updated, LocalDate previousPlan, LocalDate planned); }

    private final Context context;
    private Board board;
    private final Task original;
    private final Consumer<UUID> openLinked;
    private final UUID id;
    private final LocalDate previousPlan;
    private final Form form;
    private final Ui.Field title;
    private final Ui.Field details;
    private final Ui.Field motivation;
    private final LinearLayout commentsPanel;
    private final LinearLayout linkPanel;
    private final TextView closedButton;
    private final SwitchMaterial event;
    private final TextView deadline;
    private final TextView planButton;
    private final TextView triggerLink;
    private final ArrayList<Task.Comment> comments;
    private final Map<Task.Relation, List<UUID>> links = new EnumMap<>(Task.Relation.class);
    private Task.Status status;
    private String location;
    private LocalDate due;
    private boolean indexOnClose;
    private LocalDate closedOn;
    private LocalDate planned;

    public TaskEditor(Context context, Board board, Task task, LocalDate initialPlan,
                      CalendarDialog.MonthLoader calendar, Runnable back, Consumer<UUID> openLinked,
                      Consumer<UUID> openTrigger, Save save) {
        this.context = context;
        this.board = board;
        original = task;
        this.openLinked = openLinked;
        planned = initialPlan;
        previousPlan = task == null ? null : initialPlan;
        id = task == null ? UUID.randomUUID() : task.id();
        comments = new ArrayList<>(task == null ? List.of() : task.comments());
        if (task != null) task.links().forEach((type, ids) -> links.put(type, new ArrayList<>(ids)));
        status = task == null ? Task.Status.OPEN : task.status();
        location = task == null ? Task.NO_LOCATION : task.location();
        due = task == null ? null : task.due();
        indexOnClose = initialIndexOnClose(task);
        closedOn = task == null ? null : task.closedOn();

        form = new Form(context, task == null ? "Новая задача" : "Задача", back);
        form.icon(R.drawable.ic_save, "Сохранить задачу", () -> save(save));
        title = form.field("Заголовок", task == null ? "" : task.title(), false);
        // Keep single-line keyboard input while allowing the field to wrap and grow.
        title.input().setMaxLines(Integer.MAX_VALUE);
        title.input().setHorizontallyScrolling(false);
        var selectors = Ui.row(context);
        if (task != null) {
            var statusButton = Ui.action(context, status.label, () -> {});
            statusButton.setOnClickListener(v -> Form.select(context, List.of(Task.Status.values()), status, value -> {
                if (value == Task.Status.OPEN && status != Task.Status.OPEN
                        && task.status() != Task.Status.OPEN && planned == null)
                    planned = task.planOnReopen(LocalDate.now());
                status = value;
                statusButton.setText(value.label);
                if (value != Task.Status.OPEN && closedOn == null) closedOn = LocalDate.now();
                updateDates();
            }));
            Ui.add(selectors, statusButton, 0, Ui.WRAP, 1);
        }
        var placeButton = Ui.action(context, Task.locationLabel(location), () -> {});
        placeButton.setOnClickListener(v -> Form.selectLocation(context, board.locations, location, value -> {
            location = value;
            placeButton.setText(Task.locationLabel(value));
        }));
        Ui.add(selectors, placeButton, 0, Ui.WRAP, 1);
        Form.add(form.body, selectors);

        event = new SwitchMaterial(context);
        event.setText(R.string.event);
        event.setMinHeight(Ui.dp(context, 48));
        Ui.pad(event, 8, 0);
        event.setOnCheckedChangeListener((button, checked) -> {
            if (status != Task.Status.OPEN || checked == Board.isEvent(planned, due)) return;
            if (checked) {
                planned = Board.eventDate(planned, due, LocalDate.now());
                due = planned;
            } else {
                due = null;
            }
            updateDates();
        });
        Form.add(form.body, event);

        deadline = Ui.action(context, "", () -> Dialogs.date(context, due, true, value -> {
            due = value;
            updateDates();
        }));
        deadline.setOnLongClickListener(v -> {
            due = null;
            updateDates();
            return true;
        });
        Form.add(form.body, deadline);

        closedButton = Ui.action(context, "", () -> Dialogs.date(context,
                closedOn == null ? LocalDate.now() : closedOn, date -> {
                    closedOn = date;
                    updateDates();
                }));
        Form.add(form.body, closedButton);
        planButton = Ui.action(context, "", () -> {
            boolean linked = event.isChecked();
            CalendarDialog.show(context, planned, !linked, calendar, LocalDate.now(), linked ? null : due, date -> {
                planned = date;
                if (linked) due = date;
                updateDates();
            });
        });
        Form.add(form.body, planButton);
        updateDates();

        var search = new SwitchMaterial(context);
        search.setChecked(indexOnClose);
        search.setText(searchLabel());
        search.setTextColor(Ui.TEXT);
        search.setMinHeight(Ui.dp(context, 48));
        Ui.pad(search, 8, 0);
        search.setOnCheckedChangeListener((button, checked) -> {
            indexOnClose = checked;
            search.setText(searchLabel());
        });
        Form.add(form.body, search);

        triggerLink = task == null || task.trigger() == null ? null : Ui.action(context, "", () -> {
            Dialogs.dismissKeyboard(title.input());
            openTrigger.accept(task.trigger());
        });
        if (triggerLink != null) {
            updateTrigger();
            Form.add(form.body, triggerLink);
        }

        details = form.field("Подробности", task == null ? "" : task.details(), true);
        motivation = form.field("Зачем делать", task == null ? "" : task.motivation(), true);

        var linksRow = Ui.row(context);
        Ui.add(linksRow, Ui.label(context, "Связи", 16), 0, Ui.WRAP, 1);
        Ui.icon(linksRow, Ui.icon(context, R.drawable.ic_link, "Добавить связь",
                () -> Form.select(context, List.of(Task.Relation.values()), null, this::findLink)));
        Form.add(form.body, linksRow);
        linkPanel = Ui.column(context);
        form.body.addView(linkPanel);
        renderLinks();

        var commentsRow = Ui.row(context);
        Ui.add(commentsRow, Ui.label(context, "Комментарии", 16), 0, Ui.WRAP, 1);
        Ui.icon(commentsRow, Ui.icon(context, R.drawable.ic_add, "Добавить комментарий", () -> comment(null)));
        Form.add(form.body, commentsRow);
        commentsPanel = Ui.column(context);
        form.body.addView(commentsPanel);
        renderComments();
        if (task == null) {
            title.input().requestFocus();
            title.input().postDelayed(() -> {
                if (title.input().hasWindowFocus() && title.input().hasFocus())
                    context.getSystemService(android.view.inputmethod.InputMethodManager.class)
                            .showSoftInput(title.input(), android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }, 180);
        }
    }

    public View view() { return form.root; }

    public void updateBoard(Board value) {
        board = value;
        updateTrigger();
        renderLinks();
    }

    private void updateTrigger() {
        if (triggerLink == null) return;
        var source = board.triggers.stream().filter(trigger -> trigger.id().equals(original.trigger()))
                .findFirst().orElse(null);
        triggerLink.setText(source == null ? "Триггер удалён" : "Создано из триггера · " + source.title());
        triggerLink.setEnabled(source != null);
    }

    static boolean initialIndexOnClose(Task task) {
        return task != null && task.indexOnClose();
    }

    private String searchLabel() {
        return indexOnClose ? "Добавить в поиск после закрытия" : "Не добавлять в поиск после закрытия";
    }

    private void updateDates() {
        closedButton.setVisibility(status == Task.Status.OPEN ? View.GONE : View.VISIBLE);
        closedButton.setText(context.getString(R.string.closed_date, closedOn));
        boolean open = status == Task.Status.OPEN;
        boolean linked = open && Board.isEvent(planned, due);
        event.setVisibility(open ? View.VISIBLE : View.GONE);
        event.setChecked(linked);
        event.setTextColor(linked ? Ui.ACCENT : Ui.TEXT);
        deadline.setVisibility(linked ? View.GONE : View.VISIBLE);
        deadline.setText(context.getString(R.string.deadline_date, due == null ? "—" : due));
        planButton.setVisibility(open ? View.VISIBLE : View.GONE);
        planButton.setText(linked ? context.getString(R.string.event_date, planned)
                : planned == null ? "Запланировать" : context.getString(R.string.planned_date, planned));
    }

    private void save(Save callback) {
        if (title.text().isBlank()) {
            title.layout().setError("Укажите заголовок");
            title.input().requestFocus();
            return;
        }
        try {
            var now = OffsetDateTime.now();
            Task base = original == null ? Task.create(id, title.text(), location, now, due, null) : original;
            Task updated = base.edit(title.text(), details.text(), motivation.text(), due, indexOnClose, location, comments, links)
                    .changeStatus(status, closedOn, now);
            Dialogs.dismissKeyboard(title.input());
            callback.save(original, updated, previousPlan, planned);
        } catch (IllegalArgumentException ex) {
            new AlertDialog.Builder(context).setMessage(ex.getMessage()).setPositiveButton("ОК", null).show();
        }
    }

    private void renderLinks() {
        linkPanel.removeAllViews();
        for (Task.Relation type : Task.Relation.values()) {
            var ids = links.getOrDefault(type, List.of());
            if (ids.isEmpty()) continue;
            var caption = Ui.label(context, type.label, 13);
            caption.setTextColor(Ui.SECONDARY);
            Form.add(linkPanel, caption);
            for (UUID other : ids) {
                var row = Ui.row(context);
                Board.Card task = board.card(other);
                var link = Ui.action(context, task == null ? other.toString() : task.title(), () -> {
                    Dialogs.dismissKeyboard(title.input());
                    openLinked.accept(other);
                });
                Ui.add(row, link, 0, Ui.WRAP, 1);
                Ui.icon(row, Ui.icon(context, R.drawable.ic_clear, "Убрать связь", () -> {
                    ids.remove(other);
                    renderLinks();
                }));
                linkPanel.addView(row);
            }
        }
        linkPanel.setVisibility(linkPanel.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private void findLink(Task.Relation type) {
        var box = Ui.column(context);
        Ui.pad(box, 12, 8);
        var field = Ui.field(context, "Поиск задачи", "", false);
        box.addView(field.layout());
        var scroll = new ScrollView(context);
        var results = Ui.column(context);
        scroll.addView(results);
        Form.add(box, scroll);
        var dialog = new AlertDialog.Builder(context).setTitle(type.label).setView(box)
                .setNegativeButton("Отмена", null).create();
        var refresh = (java.util.function.Consumer<String>) text -> {
            results.removeAllViews();
            var linked = java.util.Set.copyOf(links.getOrDefault(type, List.of()));
            for (Board.Card target : board.searchLinks(text, id, linked)) {
                String label = target.status() == Task.Status.OPEN
                        ? target.title() : target.title() + " · " + target.status().label;
                results.addView(Ui.action(context, label, () -> {
                    links.computeIfAbsent(type, key -> new ArrayList<>()).add(target.id());
                    dialog.dismiss();
                    renderLinks();
                }));
            }
        };
        Dialogs.changes(field, refresh);
        refresh.accept("");
        dialog.show();
        focus(dialog, field);
    }

    private void renderComments() {
        commentsPanel.removeAllViews();
        for (var entry : comments) {
            var column = Ui.column(context);
            column.setBackground(Ui.surface());
            var header = Ui.row(context);
            Ui.pad(header, 8, 0);
            String date = entry.date().toLocalDate() + " · " + entry.date().toLocalTime().withSecond(0).withNano(0);
            Ui.add(header, Ui.label(context, date, 13), 0, Ui.WRAP, 1);
            Ui.icon(header, Ui.icon(context, R.drawable.ic_delete, "Удалить комментарий", () -> {
                comments.remove(entry);
                renderComments();
            }));
            column.addView(header);
            var text = Ui.label(context, entry.text(), 15);
            Ui.pad(text, 8, 8);
            Ui.selectable(text);
            text.setOnClickListener(v -> comment(entry));
            column.addView(text);
            Form.add(commentsPanel, column);
        }
        commentsPanel.setVisibility(comments.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void comment(Task.Comment existing) {
        var box = Ui.column(context);
        Ui.pad(box, 12, 8);
        var field = Ui.field(context, "Комментарий", existing == null ? "" : existing.text(), true);
        box.addView(field.layout());
        var dialog = new AlertDialog.Builder(context).setView(box).setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (field.text().isBlank()) {
                field.layout().setError("Введите комментарий");
                return;
            }
            if (existing == null) comments.add(0, new Task.Comment(UUID.randomUUID(), OffsetDateTime.now(), field.text(), false));
            else comments.set(comments.indexOf(existing),
                    new Task.Comment(existing.id(), existing.date(), field.text(), existing.statusChange()));
            dialog.dismiss();
            renderComments();
        });
        focus(dialog, field);
    }

    private static void focus(Dialog dialog, Ui.Field field) {
        field.input().requestFocus();
        if (dialog.getWindow() != null)
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
}
