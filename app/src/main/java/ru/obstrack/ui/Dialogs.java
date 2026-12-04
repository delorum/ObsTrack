package ru.obstrack.ui;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;

import androidx.appcompat.app.AlertDialog;

import java.time.LocalDate;
import java.util.function.Consumer;

final class Dialogs {
    private Dialogs() {}

    static void date(Context context, LocalDate selected, Consumer<LocalDate> result) {
        date(context, selected, false, result);
    }

    static void date(Context context, LocalDate selected, boolean clearable, Consumer<LocalDate> result) {
        CalendarDialog.show(context, selected, clearable, result);
    }

    static void menu(Context context, String[] choices, java.util.function.IntConsumer listener) {
        new AlertDialog.Builder(context).setItems(choices, (dialog, index) -> listener.accept(index)).show();
    }

    static void changes(Ui.Field field, Consumer<String> callback) {
        field.input().addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                callback.accept(value.toString());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
    }

    static void dismissKeyboard(View view) {
        var keyboard = view.getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
        keyboard.hideSoftInputFromWindow(view.getWindowToken(), 0);
        view.clearFocus();
    }
}
