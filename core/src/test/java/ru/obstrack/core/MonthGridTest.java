package ru.obstrack.core;

import org.junit.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class MonthGridTest {
    @Test public void monthStartsInItsWeekdayColumnAndOnlyContainsItsOwnDates() {
        var grid = new MonthGrid(YearMonth.of(2026, 12));
        assertNull(grid.dateAt(0));
        assertEquals(LocalDate.of(2026, 12, 1), grid.dateAt(1));
        assertEquals(LocalDate.of(2026, 12, 7), grid.dateAt(7));
        assertEquals(LocalDate.of(2026, 12, 31), grid.dateAt(31));
        assertNull(grid.dateAt(32));
    }

    @Test public void leapFebruaryAndRegularFebruaryHaveDifferentFinalCells() {
        var leap = new MonthGrid(YearMonth.of(2024, 2));
        var regular = new MonthGrid(YearMonth.of(2025, 2));

        assertEquals(LocalDate.of(2024, 2, 29), leap.dateAt(31));
        assertNull(leap.dateAt(32));
        assertEquals(LocalDate.of(2025, 2, 28), regular.dateAt(32));
        assertNull(regular.dateAt(33));
    }

    @Test public void lateStartingMonthUsesSixthRow() {
        var grid = new MonthGrid(YearMonth.of(2021, 5));
        assertNull(grid.dateAt(4));
        assertEquals(LocalDate.of(2021, 5, 1), grid.dateAt(5));
        assertEquals(LocalDate.of(2021, 5, 31), grid.dateAt(35));
        assertNull(grid.dateAt(36));
    }

    @Test public void everyDateAppearsExactlyOnceEvenAcrossNewYear() {
        for (YearMonth month : List.of(YearMonth.of(2025, 12), YearMonth.of(2026, 1))) {
            var grid = new MonthGrid(month);
            var dates = new ArrayList<LocalDate>();
            for (int i = 0; i < MonthGrid.ROWS * MonthGrid.COLUMNS; i++) {
                LocalDate date = grid.dateAt(i);
                if (date != null) dates.add(date);
            }
            assertEquals(month.lengthOfMonth(), dates.size());
            assertEquals(month.atDay(1), dates.get(0));
            assertEquals(month.atEndOfMonth(), dates.get(dates.size() - 1));
            assertEquals(dates.size(), dates.stream().distinct().count());
        }
    }

    @Test public void yearPickerAcceptsSupportedYears() {
        assertFalse(MonthGrid.supportsYear(0));
        assertTrue(MonthGrid.supportsYear(1));
        assertTrue(MonthGrid.supportsYear(9999));
        assertFalse(MonthGrid.supportsYear(10000));
    }
}
