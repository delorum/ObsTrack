package ru.obstrack.ui;

import org.junit.Test;

import java.time.LocalDate;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CalendarDialogTest {
    @Test public void planningIncludesTodayAndDeadlineAcrossMonths() {
        var today = LocalDate.of(2026, 12, 31);
        var due = today.plusDays(2);
        assertFalse(CalendarDialog.selectable(today.minusDays(1), today, due));
        assertTrue(CalendarDialog.selectable(today, today, due));
        assertTrue(CalendarDialog.selectable(today.plusDays(1), today, due));
        assertTrue(CalendarDialog.selectable(due, today, due));
        assertFalse(CalendarDialog.selectable(due.plusDays(1), today, due));
        assertTrue(CalendarDialog.selectable(today, today, today));
        assertFalse(CalendarDialog.selectable(today, today, today.minusDays(1)));
    }

    @Test public void noDeadlineLeavesFutureDatesAvailableAndBrowsingAllowsPastDates() {
        var today = LocalDate.of(2026, 12, 31);
        assertTrue(CalendarDialog.selectable(today.plusYears(1), today, null));
        assertTrue(CalendarDialog.selectable(today.minusDays(1), null, null));
        assertFalse(CalendarDialog.selectable(null, null, null));
    }
}
