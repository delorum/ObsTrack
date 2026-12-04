package ru.obstrack.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.Board;
import ru.obstrack.core.MonthGrid;

final class CalendarDialog {
    private static final Locale RU = Locale.forLanguageTag("ru");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", RU);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", RU);
    private static final String COUNTER_SEPARATOR = " · ";
    private static final int SOLVED = 0xffa7cd65;
    private static final List<String> WEEKDAYS = List.of("пн", "вт", "ср", "чт", "пт", "сб", "вс");

    private final Context context;
    private final LocalDate today = LocalDate.now();
    private final LocalDate selected;
    private final LocalDate minimum;
    private final LocalDate maximum;
    private final Board board;
    private final Consumer<LocalDate> result;
    private final AlertDialog dialog;
    private final ImageButton previous;
    private final ImageButton next;
    private final TextView title;
    private final TextView[] cells = new TextView[MonthGrid.ROWS * MonthGrid.COLUMNS];
    private YearMonth month;

    static void show(Context context, LocalDate selected, boolean clearable, Consumer<LocalDate> result) {
        show(context, selected, clearable, null, null, null, result);
    }

    static void show(Context context, LocalDate selected, boolean clearable, Board board,
                     LocalDate minimum, LocalDate maximum, Consumer<LocalDate> result) {
        new CalendarDialog(context, selected, clearable, board, minimum, maximum, result).open();
    }

    private CalendarDialog(Context context, LocalDate selected, boolean clearable, Board board,
                           LocalDate minimum, LocalDate maximum, Consumer<LocalDate> result) {
        this.context = context;
        this.selected = selected;
        this.board = board;
        this.minimum = minimum;
        this.maximum = maximum;
        this.result = result;
        LocalDate anchor = selected != null && MonthGrid.supportsYear(selected.getYear()) ? selected : today;
        if (minimum != null && anchor.isBefore(minimum)) anchor = minimum;
        if (maximum != null && anchor.isAfter(maximum) && (minimum == null || !maximum.isBefore(minimum)))
            anchor = maximum;
        month = YearMonth.from(anchor);

        var content = Ui.column(context);
        Ui.pad(content, 8, 8);
        var header = Ui.row(context);
        previous = Ui.icon(context, R.drawable.ic_left, "Предыдущий месяц", () -> changeMonth(month.minusMonths(1)));
        next = Ui.icon(context, R.drawable.ic_right, "Следующий месяц", () -> changeMonth(month.plusMonths(1)));
        title = Ui.action(context, "", this::chooseMonth);
        title.setGravity(Gravity.CENTER);
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        Ui.icon(header, previous);
        Ui.add(header, title, 0, Ui.WRAP, 1);
        Ui.icon(header, next);
        content.addView(header);

        var weekdays = gridRow();
        for (String day : WEEKDAYS) {
            var label = Ui.label(context, day, 12);
            label.setGravity(Gravity.CENTER);
            label.setTextColor(Ui.SECONDARY);
            weekdays.addView(label, cellLayout(28));
        }
        content.addView(weekdays);

        for (int week = 0; week < MonthGrid.ROWS; week++) {
            var row = gridRow();
            for (int weekday = 0; weekday < MonthGrid.COLUMNS; weekday++) {
                var cell = Ui.label(context, "", 17);
                cell.setGravity(Gravity.CENTER);
                cell.setTypeface(null, Typeface.BOLD);
                cell.setOnClickListener(view -> select((LocalDate) view.getTag()));
                cells[week * MonthGrid.COLUMNS + weekday] = cell;
                row.addView(cell, cellLayout(board == null ? 44 : 52));
            }
            content.addView(row);
        }

        if (board != null) {
            var legend = Ui.label(context, "", 12);
            var legendText = new SpannableStringBuilder();
            appendColor(legendText, "Запланировано", Ui.ACCENT);
            legendText.append(COUNTER_SEPARATOR);
            appendColor(legendText, "Решено", SOLVED);
            legendText.append(COUNTER_SEPARATOR);
            appendColor(legendText, "Прочие", Ui.RED);
            legend.setText(legendText);
            legend.setGravity(Gravity.CENTER);
            Ui.pad(legend, 0, 4);
            content.addView(legend);
        }

        var builder = dialogBuilder(content).setNegativeButton("Закрыть", null);
        if (clearable) builder.setNeutralButton("Очистить", (window, button) -> result.accept(null));
        dialog = builder.create();
    }

    private void open() {
        changeMonth(month);
        showWindow(dialog);
    }

    private void changeMonth(YearMonth value) {
        if (!MonthGrid.supportsYear(value.getYear())) return;
        month = value;
        String caption = capitalize(value.format(MONTH));
        title.setText(caption);
        title.setContentDescription(caption + " · Выбрать месяц и год");
        monthArrow(previous, value.minusMonths(1));
        monthArrow(next, value.plusMonths(1));

        var grid = new MonthGrid(value);
        for (int i = 0; i < cells.length; i++) {
            TextView cell = cells[i];
            LocalDate date = grid.dateAt(i);
            cell.setTag(date);
            cell.setVisibility(date == null ? View.INVISIBLE : View.VISIBLE);
            if (date == null) continue;
            boolean chosen = date.equals(selected);
            boolean current = date.equals(today);
            boolean enabled = (minimum == null || !date.isBefore(minimum))
                    && (maximum == null || !date.isAfter(maximum));
            cell.setEnabled(enabled);
            cell.setTextColor(!enabled ? Ui.SECONDARY : chosen || current ? Ui.ACCENT : Ui.TEXT);
            bindDate(cell, date, current);
            cell.setSelected(chosen);
            if (chosen) cell.setBackground(selectedBorder());
            else Ui.selectable(cell);
        }
    }

    private void monthArrow(ImageButton arrow, YearMonth target) {
        boolean enabled = available(target);
        arrow.setEnabled(enabled);
        arrow.setImageTintList(ColorStateList.valueOf(enabled ? Ui.ACCENT : Ui.SECONDARY));
    }

    private boolean available(YearMonth value) {
        return MonthGrid.supportsYear(value.getYear())
                && (minimum == null || !value.atEndOfMonth().isBefore(minimum))
                && (maximum == null || !value.atDay(1).isAfter(maximum));
    }

    private void bindDate(TextView cell, LocalDate date, boolean current) {
        var description = new StringBuilder(date.format(DATE));
        if (current) description.append(" · Сегодня");
        var text = new SpannableStringBuilder(Integer.toString(date.getDayOfMonth()));
        if (board != null) {
            var counts = board.dayCounts(date, today);
            int start = text.length();
            appendCounter(text, description, start, counts.planned(), "Запланировано", Ui.ACCENT);
            appendCounter(text, description, start, counts.solved(), "Решено", SOLVED);
            appendCounter(text, description, start, counts.otherClosed(), "Прочие завершённые", Ui.RED);
            if (text.length() > start) text.setSpan(new RelativeSizeSpan(.65f), start, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        cell.setText(text);
        cell.setContentDescription(description.toString());
    }

    private static void appendCounter(SpannableStringBuilder text, StringBuilder description, int start,
                                      int count, String label, int color) {
        if (count == 0) return;
        text.append(text.length() == start ? "\n" : COUNTER_SEPARATOR);
        appendColor(text, Integer.toString(count), color);
        description.append(COUNTER_SEPARATOR).append(label).append(": ").append(count);
    }

    private static void appendColor(SpannableStringBuilder text, String value, int color) {
        int start = text.length();
        text.append(value);
        text.setSpan(new ForegroundColorSpan(color), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void select(LocalDate date) {
        dialog.dismiss();
        result.accept(date);
    }

    private void chooseMonth() {
        var content = Ui.column(context);
        Ui.pad(content, 12, 8);
        var year = Ui.field(context, "Год", Integer.toString(month.getYear()), false);
        year.input().setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        year.input().setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        year.input().setSelectAllOnFocus(true);
        content.addView(year.layout());
        content.setFocusableInTouchMode(true);

        var picker = dialogBuilder(content).setNegativeButton("Назад", null).create();
        for (int start = 1; start <= 12; start += 3) {
            var row = Ui.row(context);
            for (int i = start; i < start + 3; i++) {
                Month option = Month.of(i);
                String label = capitalize(option.getDisplayName(TextStyle.SHORT_STANDALONE, RU));
                var button = Ui.action(context, label, () -> {
                    int value = parseYear(year.text());
                    if (!MonthGrid.supportsYear(value)) {
                        year.layout().setError("Укажите год от " + MonthGrid.MIN_YEAR + " до " + MonthGrid.MAX_YEAR);
                        return;
                    }
                    YearMonth target = YearMonth.of(value, option);
                    if (!available(target)) {
                        year.layout().setError("Выберите месяц в доступном диапазоне");
                        return;
                    }
                    Dialogs.dismissKeyboard(year.input());
                    picker.dismiss();
                    changeMonth(target);
                });
                button.setContentDescription(capitalize(option.getDisplayName(TextStyle.FULL_STANDALONE, RU)));
                button.setGravity(Gravity.CENTER);
                button.setTextColor(option == month.getMonth() ? Ui.ACCENT : Ui.TEXT);
                if (option == month.getMonth()) button.setBackground(selectedBorder());
                Ui.add(row, button, 0, Ui.WRAP, 1);
            }
            Form.add(content, row);
        }
        content.requestFocus();
        showWindow(picker);
    }

    private static int parseYear(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private MaterialAlertDialogBuilder dialogBuilder(LinearLayout content) {
        var scroll = new ScrollView(context);
        scroll.addView(content);
        int inset = Ui.dp(context, 4);
        return new MaterialAlertDialogBuilder(context)
                .setBackgroundInsetStart(inset).setBackgroundInsetEnd(inset).setView(scroll);
    }

    private void showWindow(AlertDialog window) {
        window.show();
        int width = Math.min(Ui.dp(context, 400),
                context.getResources().getDisplayMetrics().widthPixels - Ui.dp(context, 16));
        window.getWindow().setLayout(width, Ui.WRAP);
    }

    private LinearLayout gridRow() {
        var row = Ui.row(context);
        row.setBaselineAligned(false);
        return row;
    }

    private LinearLayout.LayoutParams cellLayout(int height) {
        return new LinearLayout.LayoutParams(0, Ui.dp(context, height), 1);
    }

    private GradientDrawable selectedBorder() {
        var border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setStroke(Ui.dp(context, 1), Ui.ACCENT);
        border.setCornerRadius(Ui.dp(context, 10));
        return border;
    }

    private static String capitalize(String value) {
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
}
