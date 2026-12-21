package ru.obstrack.ui;

import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.Task;
import ru.obstrack.core.Trigger;
import ru.obstrack.core.TriggerHistory;

public final class TriggerEditor {
    private final Form form;
    private final Ui.Field title;
    private final Ui.Field interval;
    private final Ui.Field deadline;
    private final Ui.Field details;
    private final Ui.Field motivation;
    private final UUID id;
    private final LinearLayout historyList;
    private final Consumer<UUID> openTask;
    private TextView historyCaption;
    private List<TriggerHistory.Entry> shownHistory;
    private Trigger.Mode mode;
    private Trigger.Unit unit;
    private LocalDate start;
    private String location;

    public TriggerEditor(Context context, Trigger trigger, List<String> locations, List<TriggerHistory.Entry> history,
                         Runnable back, Consumer<UUID> openTask, Consumer<Trigger> save, Consumer<UUID> delete) {
        this.openTask = openTask;
        historyList = Ui.column(context);
        id = trigger == null ? UUID.randomUUID() : trigger.id();
        mode = trigger == null ? Trigger.Mode.CALENDAR : trigger.mode();
        unit = trigger == null ? Trigger.Unit.DAYS : trigger.unit();
        start = trigger == null ? LocalDate.now() : trigger.start();
        location = trigger == null ? Task.NO_LOCATION : trigger.location();

        form = new Form(context, trigger == null ? "Новый триггер" : "Триггер", back);
        if (trigger != null) form.icon(R.drawable.ic_delete, "Удалить триггер", () ->
                new AlertDialog.Builder(context).setMessage("Удалить расписание? Созданные задачи сохранятся.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Удалить", (dialog, button) -> delete.accept(id)).show());
        form.icon(R.drawable.ic_save, "Сохранить триггер", () -> save(save));
        title = form.field("Заголовок задачи", trigger == null ? "" : trigger.title(), false);

        var selectors = Ui.row(context);
        var repeat = Ui.action(context, mode.toString(), () -> {});
        repeat.setOnClickListener(v -> Form.select(context, List.of(Trigger.Mode.values()), mode, value -> {
            mode = value;
            repeat.setText(value.toString());
        }));
        Ui.add(selectors, repeat, 0, Ui.WRAP, 1);
        var place = Ui.action(context, Task.locationLabel(location), () -> {});
        place.setOnClickListener(v -> Form.selectLocation(context, locations, location, value -> {
            location = value;
            place.setText(Task.locationLabel(value));
        }));
        Ui.add(selectors, place, 0, Ui.WRAP, 1);
        Form.add(form.body, selectors);

        var periods = Ui.row(context);
        interval = Ui.field(context, "Интервал", trigger == null ? "1" : String.valueOf(trigger.interval()), false);
        interval.input().setInputType(InputType.TYPE_CLASS_NUMBER);
        Ui.add(periods, interval.layout(), 0, Ui.WRAP, 1);
        var period = Ui.action(context, unit.toString(), () -> {});
        period.setOnClickListener(v -> Form.select(context, List.of(Trigger.Unit.values()), unit, value -> {
            unit = value;
            period.setText(value.toString());
        }));
        Ui.add(periods, period, 0, Ui.WRAP, 1);
        Form.add(form.body, periods);

        Form.add(form.body, Form.date(context, "Дата первого плана", start, false, value -> start = value));
        deadline = form.field("Срок выполнения в днях", trigger == null || trigger.deadlineDays() == null
                ? "" : trigger.deadlineDays().toString(), false);
        deadline.input().setInputType(InputType.TYPE_CLASS_NUMBER);
        details = form.field("Детали реализации", trigger == null ? "" : trigger.details(), true);
        motivation = form.field("Зачем делать", trigger == null ? "" : trigger.motivation(), true);
        if (trigger != null) {
            addHistory(context);
            updateHistory(history);
        }
    }

    private void addHistory(Context context) {
        historyList.setVisibility(View.GONE);
        var header = Ui.row(context);
        var toggle = Ui.icon(context, R.drawable.ic_right, "Раскрыть последние задачи", () -> {});
        Ui.icon(header, toggle);
        historyCaption = Ui.action(context, "", toggle::performClick);
        Ui.add(header, historyCaption, 0, Ui.WRAP, 1);
        toggle.setOnClickListener(view -> {
            boolean expanded = historyList.getVisibility() == View.VISIBLE;
            historyList.setVisibility(expanded ? View.GONE : View.VISIBLE);
            toggle.setImageResource(expanded ? R.drawable.ic_right : R.drawable.ic_down);
            toggle.setContentDescription(expanded ? "Раскрыть последние задачи" : "Свернуть последние задачи");
        });
        Form.add(form.body, header);
        Form.add(form.body, historyList);
    }

    public void updateHistory(List<TriggerHistory.Entry> history) {
        if (history.equals(shownHistory)) return;
        shownHistory = List.copyOf(history);
        historyCaption.setText("Последние задачи · " + history.size());
        historyList.removeAllViews();
        Context context = form.context;
        if (history.isEmpty()) Form.add(historyList, Ui.label(context, "Задач пока нет", 14));

        var selectable = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, selectable, true);
        for (var entry : history) {
            var row = Ui.column(context);
            Ui.pad(row, 8, 8);
            row.setMinimumHeight(Ui.dp(context, 48));
            row.setBackground(Ui.surface());
            row.setForeground(context.getDrawable(selectable.resourceId));
            var name = Ui.label(context, entry.title(), 15);
            name.setTextColor(Ui.ACCENT);
            Form.add(row, name);
            String dates = "Создана " + entry.created().toLocalDate();
            if (entry.closedOn() != null) dates += " · Закрыта " + entry.closedOn();
            String summary = dates + " · " + entry.status().label;
            var metadata = Ui.label(context, summary, 13);
            metadata.setTextColor(Ui.SECONDARY);
            Form.add(row, metadata);
            row.setContentDescription(entry.title() + " · " + summary);
            row.setFocusable(true);
            row.setOnClickListener(view -> {
                Dialogs.dismissKeyboard(title.input());
                openTask.accept(entry.id());
            });
            Form.add(historyList, row);
        }
    }

    public View view() { return form.root; }

    private void save(Consumer<Trigger> callback) {
        try {
            int amount = Integer.parseInt(interval.text().strip());
            Integer due = deadline.text().isBlank() ? null : Integer.valueOf(deadline.text().strip());
            var trigger = new Trigger(id, title.text(), location, mode, unit, amount, start, due,
                    details.text(), motivation.text());
            Dialogs.dismissKeyboard(title.input());
            callback.accept(trigger);
        } catch (NumberFormatException e) {
            new AlertDialog.Builder(form.context).setMessage("Введите целые числа в полях интервала и сроков.")
                    .setPositiveButton("ОК", null).show();
        } catch (IllegalArgumentException e) {
            new AlertDialog.Builder(form.context).setMessage(e.getMessage()).setPositiveButton("ОК", null).show();
        }
    }
}
