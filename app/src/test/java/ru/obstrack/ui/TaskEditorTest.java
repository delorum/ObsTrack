package ru.obstrack.ui;

import org.junit.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import ru.obstrack.core.Task;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TaskEditorTest {
    @Test public void searchStartsOffForNewTasksAndPreservesSavedChoice() {
        assertFalse(TaskEditor.initialIndexOnClose(null));
        var task = Task.create(UUID.randomUUID(), "Дело", Task.NO_LOCATION,
                OffsetDateTime.parse("2026-12-24T12:00+03:00"), null, null);
        assertTrue(TaskEditor.initialIndexOnClose(task));
        var hidden = task.edit(task.title(), task.details(), task.motivation(), task.due(),
                false, task.location(), task.comments(), task.links());
        assertFalse(TaskEditor.initialIndexOnClose(hidden));
    }
}
