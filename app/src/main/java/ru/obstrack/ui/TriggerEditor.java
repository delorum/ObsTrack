package ru.obstrack.ui;

import android.content.Context;
import android.text.InputType;
import android.view.View;

import androidx.appcompat.app.AlertDialog;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.Task;
import ru.obstrack.core.Trigger;

public final class TriggerEditor {
    private final Form form;
    private final Ui.Field title;
    private final Ui.Field interval;
    private final Ui.Field deadline;
    private final Ui.Field after;
    private final Ui.Field details;
    private final Ui.Field motivation;
    private final UUID id;
    private Trigger.Mode mode;
    private Trigger.Unit unit;
    private LocalDate start;
    private String location;

    public TriggerEditor(Context context, Trigger trigger, List<String> locations, Runnable back,
                         Consumer<Trigger> save, Consumer<UUID> delete) {
        id = trigger == null ? UUID.randomUUID() : trigger.id();
        mode = trigger == null ? Trigger.Mode.CALENDAR : trigger.mode();
        unit = trigger == null ? Trigger.Unit.DAYS : trigger.unit();
        start = trigger == null ? LocalDate.now() : trigger.start();
        location = trigger == null ? Task.ANYWHERE : trigger.location();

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
        var place = Ui.action(context, location, () -> {});
        place.setOnClickListener(v -> Form.select(context, locations, location, value -> {
            location = value;
            place.setText(value);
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
        after = form.field("Сделать после, дней", trigger == null || trigger.afterDays() == null
                ? "" : trigger.afterDays().toString(), false);
        after.input().setInputType(InputType.TYPE_CLASS_NUMBER);
        after.layout().setHelperText("От даты создания. 0 — показать сразу, 1 — завтра.");
        details = form.field("Детали реализации", trigger == null ? "" : trigger.details(), true);
        motivation = form.field("Зачем делать", trigger == null ? "" : trigger.motivation(), true);
    }

    public View view() { return form.root; }

    private void save(Consumer<Trigger> callback) {
        try {
            int amount = Integer.parseInt(interval.text().strip());
            Integer due = deadline.text().isBlank() ? null : Integer.valueOf(deadline.text().strip());
            Integer afterDays = after.text().isBlank() ? null : Integer.valueOf(after.text().strip());
            var trigger = new Trigger(id, title.text(), location, mode, unit, amount, start, due, afterDays,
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
