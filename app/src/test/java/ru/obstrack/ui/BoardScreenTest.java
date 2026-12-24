package ru.obstrack.ui;

import org.junit.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import ru.obstrack.core.Board.Card;
import ru.obstrack.core.Task;
import ru.obstrack.ui.BoardScreen.SearchMode;

import static org.junit.Assert.assertEquals;

public final class BoardScreenTest {
    private static final LocalDate DUE = LocalDate.of(2026, 12, 27);

    @Test public void switchesReplaceEachOtherAndCanBothBeOff() {
        var mode = SearchMode.BACKLOG;
        for (var option : List.of(SearchMode.SCHEDULED, SearchMode.CLOSED, SearchMode.SCHEDULED)) {
            var previous = mode;
            mode = mode.withSwitch(option, true);
            if (previous != SearchMode.BACKLOG) mode = mode.withSwitch(previous, false);
            assertEquals(option, mode);
            assertEquals(SearchMode.BACKLOG, mode.withSwitch(option, false));
        }
    }

    @Test public void showsLocationAndLongDeadlineInCardHint() {
        var task = new Card(UUID.randomUUID(), "Дело", Task.Status.OPEN, DUE, "Дача", true, null);
        assertEquals(List.of("Дача", "До срока: 20 дн."), BoardScreen.taskHints(task, 20, null));
        assertEquals(List.of("Дача", "Срок сегодня"), BoardScreen.taskHints(task, 0, null));
    }

    @Test public void scheduledHintsShowBareDateAndOmitEmptyLocation() {
        var task = new Card(UUID.randomUUID(), "Дело", Task.Status.OPEN, DUE, Task.NO_LOCATION, false, null);
        assertEquals(List.of("До срока: 3 дн.", "26.12.2026"), BoardScreen.taskHints(task, 3, DUE.minusDays(1)));
        var plain = new Card(UUID.randomUUID(), "Дело", Task.Status.OPEN, null, Task.NO_LOCATION, false, null);
        assertEquals(List.of("27.12.2026"), BoardScreen.taskHints(plain, Long.MAX_VALUE, DUE));
        assertEquals(List.of(), BoardScreen.taskHints(plain, Long.MAX_VALUE, null));
    }

    @Test public void closedHintsKeepDetailsAndOmitStatus() {
        for (var status : List.of(Task.Status.DONE, Task.Status.CANCELLED)) {
            var task = new Card(UUID.randomUUID(), "Дело", status, DUE, "Работа", false, null);
            assertEquals(List.of("Работа", "Сделать до: 2026-12-27"), BoardScreen.taskHints(task, -1, null));
            var plain = new Card(UUID.randomUUID(), "Дело", status, null, Task.NO_LOCATION, false, null);
            assertEquals(List.of(), BoardScreen.taskHints(plain, Long.MAX_VALUE, null));
        }
    }
}
