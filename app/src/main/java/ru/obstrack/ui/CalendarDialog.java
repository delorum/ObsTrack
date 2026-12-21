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
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import ru.obstrack.R;
import ru.obstrack.core.CalendarCounts.DayCounts;
import ru.obstrack.core.MonthGrid;

public final class CalendarDialog {
    public interface MonthLoader {
        Runnable loadMonth(YearMonth month, LocalDate today, BiConsumer<LocalDate, DayCounts> receive);
    }

    private static final Locale RU = Locale.forLanguageTag("ru");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", RU);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", RU);
    private static final String COUNTER_SEPARATOR = " · ";
    private static final List<String> WEEKDAYS = List.of("пн", "вт", "ср", "чт", "пт", "сб", "вс");

    private final Context context;
    private final LocalDate today = LocalDate.now();
    private final LocalDate selected;
    private final LocalDate minimum;
    private final LocalDate maximum;
    private final MonthLoader loader;
    private final Consumer<LocalDate> result;
    private final AlertDialog dialog;
    private final ImageButton previous;
    private final ImageButton next;
    private final TextView title;
    private final TextView oldResultsNotice;
    private final TextView[] cells = new TextView[MonthGrid.ROWS * MonthGrid.COLUMNS];
    private YearMonth month;
    private Runnable cancelMonth = () -> {};
    private int monthRequest;

    static void show(Context context, LocalDate selected, boolean clearable, Consumer<LocalDate> result) {
        show(context, selected, clearable, null, null, null, result);
    }

    static void show(Context context, LocalDate selected, boolean clearable, MonthLoader loader,
                     LocalDate minimum, LocalDate maximum, Consumer<LocalDate> result) {
        new CalendarDialog(context, selected, clearable, loader, minimum, maximum, result).open();
    }

    private CalendarDialog(Context context, LocalDate selected, boolean clearable, MonthLoader loader,
                           LocalDate minimum, LocalDate maximum, Consumer<LocalDate> result) {
        this.context = context;
        this.selected = selected;
        this.loader = loader;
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
                cell.setGravity(loader == null ? Gravity.CENTER : Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                if (loader != null) cell.setPadding(0, Ui.dp(context, 6), 0, 0);
                cell.setTypeface(null, Typeface.BOLD);
                cell.setOnClickListener(view -> select((LocalDate) view.getTag()));
                cells[week * MonthGrid.COLUMNS + weekday] = cell;
                row.addView(cell, cellLayout(loader == null ? 44 : 60));
            }
            content.addView(row);
        }

        if (loader != null) {
            var legend = Ui.label(context, "", 12);
            var legendText = new SpannableStringBuilder();
            appendColor(legendText, "В плане", Ui.TEXT);
            legendText.append(COUNTER_SEPARATOR);
            appendColor(legendText, "Срочно", Ui.RED);
            legendText.append(COUNTER_SEPARATOR);
            appendColor(legendText, "В день срока", Ui.ACCENT);
            legendText.append("\n");
            appendColor(legendText, "Сделано", Ui.SOLVED);
            legendText.append(COUNTER_SEPARATOR);
            appendColor(legendText, "Отменено", Ui.SECONDARY);
            legend.setText(legendText);
            legend.setGravity(Gravity.CENTER);
            Ui.pad(legend, 0, 4);
            content.addView(legend);
        }
        oldResultsNotice = Ui.label(context, "Старые итоги обновятся при открытии дня", 12);
        oldResultsNotice.setTextColor(Ui.SECONDARY);
        oldResultsNotice.setGravity(Gravity.CENTER);
        Ui.pad(oldResultsNotice, 0, 4);
        oldResultsNotice.setVisibility(View.INVISIBLE);
        if (loader != null) content.addView(oldResultsNotice);

        var builder = dialogBuilder(content).setNegativeButton("Закрыть", null);
        if (clearable) builder.setNeutralButton("Очистить", (window, button) -> result.accept(null));
        dialog = builder.create();
        dialog.setOnDismissListener(ignored -> {
            monthRequest++;
            cancelMonth.run();
        });
    }

    private void open() {
        showWindow(dialog);
        changeMonth(month);
    }

    private void changeMonth(YearMonth value) {
        if (!MonthGrid.supportsYear(value.getYear())) return;
        cancelMonth.run();
        int request = ++monthRequest;
        oldResultsNotice.setVisibility(View.INVISIBLE);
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
            boolean enabled = selectable(date, minimum, maximum);
            boolean chosen = enabled && date.equals(selected);
            boolean current = date.equals(today);
            cell.setEnabled(enabled);
            cell.setClickable(enabled);
            cell.setTextColor(!enabled ? Ui.SECONDARY : chosen || current ? Ui.ACCENT : Ui.TEXT);
            bindDate(cell, date, null);
            cell.setSelected(chosen);
            if (chosen) cell.setBackground(selectedBorder());
            else Ui.selectable(cell);
        }
        if (loader != null) cancelMonth = loader.loadMonth(value, today, (date, counts) -> {
            if (request != monthRequest || !dialog.isShowing() || !YearMonth.from(date).equals(value)) return;
            if (counts.oldResults()) oldResultsNotice.setVisibility(View.VISIBLE);
            for (TextView cell : cells) {
                if (date.equals(cell.getTag())) {
                    bindDate(cell, date, counts);
                    break;
                }
            }
        });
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

    private void bindDate(TextView cell, LocalDate date, DayCounts counts) {
        var description = new StringBuilder(date.format(DATE));
        if (date.equals(today)) description.append(" · Сегодня");
        var text = new SpannableStringBuilder(Integer.toString(date.getDayOfMonth()));
        if (counts != null) {
            int start = text.length();
            appendCounter(text, description, start, counts.planned(), "В плане", Ui.TEXT);
            appendCounter(text, description, start, counts.urgent(), "Срочно", Ui.RED);
            appendCounter(text, description, start, counts.onDeadline(), "В день срока", Ui.ACCENT);
            int openCounters = Integer.signum(counts.planned()) + Integer.signum(counts.urgent())
                    + Integer.signum(counts.onDeadline());
            int closedCounters = Integer.signum(counts.solved()) + Integer.signum(counts.otherClosed());
            int closedStart = openCounters + closedCounters > 2 ? text.length() : start;
            appendCounter(text, description, closedStart, counts.solved(), "Сделано", Ui.SOLVED);
            appendCounter(text, description, closedStart, counts.otherClosed(), "Отменено", Ui.SECONDARY);
            if (counts.oldResults()) description.append(" · Старый формат итогов");
            if (text.length() > start) text.setSpan(new RelativeSizeSpan(.65f), start, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        cell.setText(text);
        cell.setContentDescription(description.toString());
    }

    private static void appendCounter(SpannableStringBuilder text, StringBuilder description, int start,
                                      int count, String label, int color) {
        if (count == 0) return;
        text.append(text.length() == start ? "\n" : "·");
        appendColor(text, Integer.toString(count), color);
        description.append(COUNTER_SEPARATOR).append(label).append(": ").append(count);
    }

    private static void appendColor(SpannableStringBuilder text, String value, int color) {
        int start = text.length();
        text.append(value);
        text.setSpan(new ForegroundColorSpan(color), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    static boolean selectable(LocalDate date, LocalDate minimum, LocalDate maximum) {
        return date != null && (minimum == null || !date.isBefore(minimum))
                && (maximum == null || !date.isAfter(maximum));
    }

    private void select(LocalDate date) {
        if (!selectable(date, minimum, maximum)) return;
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
