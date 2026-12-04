package ru.obstrack.core;

import java.time.LocalDate;
import java.time.YearMonth;

/** A six-row month grid with Monday in the first column. */
public final class MonthGrid {
    public static final int COLUMNS = 7;
    public static final int ROWS = 6;
    public static final int MIN_YEAR = 1;
    public static final int MAX_YEAR = 9999;

    private final YearMonth month;
    private final int offset;
    private final int length;

    public MonthGrid(YearMonth month) {
        this.month = month;
        offset = month.atDay(1).getDayOfWeek().getValue() - 1;
        length = month.lengthOfMonth();
    }

    /** Empty cells before or after the month return null. */
    public LocalDate dateAt(int cell) {
        if (cell < 0 || cell >= ROWS * COLUMNS) throw new IndexOutOfBoundsException(cell);
        int day = cell - offset + 1;
        return day < 1 || day > length ? null : month.atDay(day);
    }

    public static boolean supportsYear(int year) {
        return year >= MIN_YEAR && year <= MAX_YEAR;
    }
}
