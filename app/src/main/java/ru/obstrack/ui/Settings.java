package ru.obstrack.ui;

import static java.util.stream.Collectors.toList;

import android.content.Context;
import android.view.View;

import java.util.List;
import java.util.function.Consumer;

import ru.obstrack.BuildConfig;
import ru.obstrack.R;
import ru.obstrack.core.Board;
import ru.obstrack.core.Trigger;

public final class Settings {
    private Settings() {}

    public static View create(Context context, String folder, Board board, Runnable back, Runnable pick, Runnable synchronize,
                              Consumer<List<String>> locations, Consumer<Trigger> edit) {
        var form = new Form(context, "Настройки", back);
        var version = Ui.label(context, context.getString(R.string.settings_version, BuildConfig.VERSION_NAME), 13);
        version.setTextColor(Ui.SECONDARY);
        Ui.pad(version, 10, 8);
        form.root.addView(version);

        Form.add(form.body, Ui.action(context, folder == null ? "Выбрать хранилище Obsidian"
                : "Хранилище · " + folder, pick));
        if (folder != null) Form.add(form.body, Ui.action(context, "Синхронизация", synchronize));
        if (board == null) return form.root;

        var places = Ui.row(context);
        Ui.add(places, Ui.label(context, "Местоположения", 16), 0, Ui.WRAP, 1);
        var values = Ui.field(context, "По одному на строку", String.join("\n", board.locations), true);
        Ui.icon(places, Ui.icon(context, R.drawable.ic_save, "Сохранить местоположения", () -> {
            List<String> names = values.text().lines().map(String::strip).filter(s -> !s.isEmpty()).collect(toList());
            Dialogs.dismissKeyboard(values.input());
            // The default stays available for task creation and removed locations.
            var result = new java.util.ArrayList<>(names);
            if (!result.contains(ru.obstrack.core.Task.ANYWHERE)) result.add(0, ru.obstrack.core.Task.ANYWHERE);
            locations.accept(result);
        }));
        Form.add(form.body, places);
        Form.add(form.body, values.layout());

        var heading = Ui.row(context);
        Ui.add(heading, Ui.label(context, "Триггеры", 16), 0, Ui.WRAP, 1);
        Ui.icon(heading, Ui.icon(context, R.drawable.ic_add, "Новый триггер", () -> edit.accept(null)));
        Form.add(form.body, heading);
        for (Trigger trigger : board.triggers) {
            var row = Ui.action(context, trigger.title(), () -> edit.accept(trigger));
            row.setBackground(Ui.surface());
            Form.add(form.body, row);
        }
        return form.root;
    }
}
