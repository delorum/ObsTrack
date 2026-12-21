package ru.obstrack.ui;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.Task;

final class Form {
    final Context context;
    final LinearLayout root;
    final LinearLayout toolbar;
    final LinearLayout body;

    Form(Context context, String title, Runnable back) {
        this.context = context;
        root = Ui.column(context);
        root.setBackgroundColor(Ui.BACKGROUND);
        toolbar = Ui.row(context);
        Ui.pad(toolbar, 10, 0);
        Ui.icon(toolbar, Ui.icon(context, R.drawable.ic_left, "Назад", back));
        var heading = Ui.label(context, title, 19);
        Ui.add(toolbar, heading, 0, Ui.WRAP, 1);
        root.addView(toolbar);
        var scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        body = Ui.column(context);
        Ui.pad(body, 10, 8);
        body.setFocusableInTouchMode(true);
        scroll.addView(body);
        body.requestFocus();
    }

    void icon(int icon, String name, Runnable action) {
        Ui.icon(toolbar, Ui.icon(context, icon, name, action));
    }

    Ui.Field field(String name, String initial, boolean multiple) {
        var field = Ui.field(context, name, initial, multiple);
        add(body, field.layout());
        return field;
    }

    static void add(LinearLayout column, View view) {
        var params = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        if (column.getChildCount() > 0) params.topMargin = Ui.dp(column.getContext(), 8);
        column.addView(view, params);
    }

    static void selectLocation(Context context, List<String> places, String selected, Consumer<String> change) {
        var options = new ArrayList<>(places);
        options.add(0, Task.NO_LOCATION_LABEL);
        select(context, options, Task.locationLabel(selected), value ->
                change.accept(value.equals(Task.NO_LOCATION_LABEL)
                        ? Task.NO_LOCATION : value));
    }

    static <T> void select(Context context, List<T> choices, T selected, Consumer<T> set) {
        String[] labels = choices.stream().map(Object::toString).toArray(String[]::new);
        new AlertDialog.Builder(context).setSingleChoiceItems(labels, selected == null ? -1 : choices.indexOf(selected),
                (dialog, index) -> {
                    set.accept(choices.get(index));
                    dialog.dismiss();
                }).setNegativeButton("Отмена", null).show();
    }

    static TextView date(Context context, String label, LocalDate initial, boolean clearable, Consumer<LocalDate> change) {
        var selected = new LocalDate[]{initial};
        var value = Ui.action(context, dateLabel(label, initial), () -> {});
        value.setOnClickListener(v -> Dialogs.date(context, selected[0], clearable, date -> {
            selected[0] = date;
            value.setText(dateLabel(label, date));
            change.accept(date);
        }));
        if (clearable) value.setOnLongClickListener(v -> {
            selected[0] = null;
            value.setText(dateLabel(label, null));
            change.accept(null);
            return true;
        });
        return value;
    }

    private static String dateLabel(String label, LocalDate date) {
        return label + " · " + (date == null ? "—" : date);
    }
}
