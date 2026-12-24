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
        assertEquals(List.of("Дача", "До срока: 20 дн."), BoardScreen.taskHints(task, 20));
        assertEquals(List.of("Дача", "Срок сегодня"), BoardScreen.taskHints(task, 0));
    }

    @Test public void showsLocationAndDueDateForClosedTasks() {
        var task = new Card(UUID.randomUUID(), "Дело", Task.Status.DONE, DUE, Task.NO_LOCATION, false, null);
        assertEquals(List.of("Любое", "Сделать до: 2026-12-27", "Сделано"), BoardScreen.taskHints(task, -1));
    }
}
