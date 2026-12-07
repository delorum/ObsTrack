package ru.obstrack.core;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public final class TrackRepositoryTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-04T10:00+03:00");
    private static final LocalDate TODAY = NOW.toLocalDate();
    private static final String LEGACY_ARCHIVE = Paths.ROOT + "/Архив повторов";
    private MemoryVault vault;
    private TrackRepository repo;

    @Before public void initialize() throws Exception {
        vault = new MemoryVault();
        reopen();
    }

    @Test public void buildsMissingClosedIndexAndKeepsItInSyncWithTaskChanges() throws Exception {
        Task active = create("Открытая");
        Task item = create("Закрытая [задача] | тест");
        repo.status(item.id(), Task.Status.DONE, TODAY, NOW);
        vault.delete(Paths.CLOSED);
        assertThrows(IOException.class, this::reopen);
        repo.synchronize(TODAY);
        String markdown = vault.read(Paths.CLOSED);
        assertTrue(markdown.contains(Markdown.wiki(item.id(), item.title())));
        var entry = ClosedIndex.read(markdown).get(item.id());
        assertEquals(item.title(), entry.title());
        assertEquals(TODAY, entry.date());
        assertEquals(Task.Status.DONE, entry.status());
        assertFalse(ClosedIndex.read(markdown).containsKey(active.id()));
        assertEquals(item.id(), board().searchLinks(item.title(), active.id(), Set.of()).get(0).id());

        Task closed = repo.task(item.id());
        Task edited = closed.edit("Новое имя", closed.details(), closed.motivation(), null,
                null, closed.location(), closed.comments(), closed.links())
                .changeStatus(Task.Status.DUPLICATE, TODAY.minusDays(1), NOW);
        repo.save(closed, edited, null, NOW);
        entry = ClosedIndex.read(vault.read(Paths.CLOSED)).get(item.id());
        assertEquals("Новое имя", entry.title());
        assertEquals(TODAY.minusDays(1), entry.date());
        assertEquals(Task.Status.DUPLICATE, entry.status());
        repo.status(item.id(), Task.Status.OPEN, null, NOW);
        assertTrue(ClosedIndex.read(vault.read(Paths.CLOSED)).isEmpty());
        assertEquals(Task.Status.OPEN, repo.task(item.id()).status());
    }

    @Test public void changingAClosedTaskPreservesOtherRowsOfPreviouslyUnopenedDays() throws Exception {
        var earlier = TODAY.minusDays(2);
        var first = create("Уже закрыта");
        var moved = create("Переносим закрытие");
        var keptToday = create("Остаётся в текущем дне");
        repo.status(first.id(), Task.Status.DONE, earlier, NOW);
        repo.status(moved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(keptToday.id(), Task.Status.DONE, TODAY, NOW);

        reopen();
        repo.status(moved.id(), Task.Status.DONE, earlier, NOW);
        assertEquals(List.of(moved.id(), first.id()), ids(closed(earlier)));
        assertEquals(List.of(keptToday.id()), ids(closed(TODAY)));

        reopen();
        repo.status(first.id(), Task.Status.CANCELLED, earlier, NOW);
        var entries = ResultsIndex.read(vault.read(Paths.results(earlier)));
        assertEquals(Task.Status.DONE, entries.get(moved.id()).status());
        assertEquals(Task.Status.CANCELLED, entries.get(first.id()).status());
    }

    @Test public void coldOpenUsesIndexesAndLoadsOnlyRequestedDayAndCard() throws Exception {
        Task active = create("Открытая");
        Task archived = create("Архивная");
        var yesterday = TODAY.minusDays(1);
        repo.status(archived.id(), Task.Status.DONE, yesterday, NOW);
        repo.schedule(active.id(), TODAY, true, NOW);

        vault.readFiles.clear();
        vault.listedDirectories.clear();
        reopen();
        repo.refresh(NOW);
        assertEquals(List.of(Paths.ROOT, Paths.TRIGGERS), vault.listedDirectories);
        assertTrue(vault.readFiles.containsAll(List.of(Paths.BACKLOG, Paths.CLOSED, Paths.PLANS)));
        assertFalse(vault.readFiles.contains(Paths.task(archived)));
        assertFalse(vault.readFiles.contains(Paths.task(active)));
        assertNull(board().card(active.id()).task());
        assertEquals(active.title(), repo.task(active.id()).title());
        assertTrue(vault.readFiles.contains(Paths.task(active)));
        assertFalse(vault.readFiles.contains(Paths.results(yesterday)));
        assertFalse(vault.readFiles.contains(Paths.plan(TODAY)));
        assertEquals(new CalendarCounts.DayCounts(0, 1, 0), calendarCounts(yesterday, TODAY));
        assertEquals(archived.id(), board().searchLinks("Архивная", active.id(), Set.of()).get(0).id());
        assertEquals(List.of(archived.id()), cardIds(closed(yesterday)));
        assertFalse(vault.readFiles.contains(Paths.task(archived)));
        assertFalse(vault.readFiles.contains(Paths.plan(yesterday)));

        var path = Paths.task(archived);
        vault.write(path, vault.read(path).replace("## Подробности\n\n", "## Подробности\n\nВнешнее изменение\n"));
        assertTrue(repo.task(archived.id()).details().contains("Внешнее изменение"));
        assertTrue(vault.readFiles.contains(path));
    }

    @Test public void closedDayCardsUseOnlyTheirOwnResultsFile() throws Exception {
        var yesterday = TODAY.minusDays(1);
        var due = TODAY.plusDays(2);
        var solved = create("Сделано [точно] | проверка", "Дача", due, null);
        var cancelled = create("Отменено в этот день", "Работа", null, null);
        repo.status(solved.id(), Task.Status.DONE, yesterday, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, yesterday, NOW);
        var index = ClosedIndex.read(vault.read(Paths.CLOSED));
        var stale = index.get(cancelled.id());
        index.put(cancelled.id(), new ClosedIndex.Entry(cancelled.id(), "Устаревший заголовок", Task.Status.DONE,
                TODAY, null, due, Task.ANYWHERE, stale.changed()));
        index.remove(solved.id());
        vault.write(Paths.CLOSED, ClosedIndex.write(index));
        vault.delete(Paths.task(solved));
        vault.delete(Paths.task(cancelled));

        reopen();
        vault.readFiles.clear();
        vault.listedDirectories.clear();
        vault.written.clear();
        assertEquals(List.of(
                new Board.Card(cancelled.id(), cancelled.title(), Task.Status.CANCELLED, null, null, "Работа", null),
                new Board.Card(solved.id(), solved.title(), Task.Status.DONE, due, null, "Дача", null)), closed(yesterday));
        assertEquals(List.of(Paths.results(yesterday)), vault.readFiles);
        assertTrue(vault.listedDirectories.isEmpty());
        assertTrue(vault.written.isEmpty());
    }

    @Test public void openingLegacyResultsAddsCardFieldsFromTheirTaskNotes() throws Exception {
        var yesterday = TODAY.minusDays(1);
        var due = TODAY.plusDays(2);
        var solved = create("Старая строка со статусом", "Дача", due, null);
        var cancelled = create("Старая строка без статуса");
        repo.status(solved.id(), Task.Status.DONE, yesterday, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, yesterday, NOW);
        String path = Paths.results(yesterday);
        vault.write(path, "# Итоги\n\n- " + Markdown.wiki(solved.id(), solved.title())
                + " <!-- obstrack:status DONE -->\n- " + Markdown.wiki(cancelled.id(), cancelled.title()) + "\n");
        vault.write(Paths.CLOSED, ClosedIndex.write(Map.of()));

        reopen();
        vault.readFiles.clear();
        assertEquals(List.of(solved.id(), cancelled.id()), ids(closed(yesterday)));
        assertTrue(vault.readFiles.containsAll(List.of(path, Paths.task(solved), Paths.task(cancelled))));
        assertFalse(vault.readFiles.contains(Paths.CLOSED));
        var updated = ResultsIndex.read(vault.read(path));
        assertEquals(due, updated.get(solved.id()).due());
        assertEquals("Дача", updated.get(solved.id()).location());
        assertEquals(Task.Status.CANCELLED, updated.get(cancelled.id()).status());
        assertEquals(new CalendarCounts.DayCounts(0, 1, 1), calendarCounts(yesterday, TODAY));

        reopen();
        vault.readFiles.clear();
        assertEquals(List.of(solved.id(), cancelled.id()), ids(closed(yesterday)));
        assertEquals(List.of(path), vault.readFiles);
    }

    @Test public void synchronizeMigratesAndRepairsBacklogResultsAndPlanIndex() throws Exception {
        Task first = create("Первая");
        Task second = create("Вторая");
        Task archived = create("Закрытая");
        var yesterday = TODAY.minusDays(1);
        repo.status(archived.id(), Task.Status.DONE, yesterday, NOW);
        repo.schedule(first.id(), TODAY, true, NOW);
        repo.schedule(second.id(), TODAY, true, NOW);
        vault.write(Paths.BACKLOG, "# Бэклог\n\n- " + Markdown.wiki(first.id(), first.title()) + "\n- повреждено\n");
        vault.write(Paths.results(yesterday), "Повреждённые итоги");
        vault.delete(Paths.PLANS);
        assertThrows(IOException.class, this::reopen);
        assertNull(vault.read(Paths.PLANS));

        vault.listedDirectories.clear();
        repo.synchronize(TODAY);
        assertTrue(vault.listedDirectories.contains(Paths.DAYS));
        assertTrue(vault.listedDirectories.contains(Paths.TASKS));
        assertEquals(List.of(first.id(), second.id()), List.copyOf(BacklogIndex.read(vault.read(Paths.BACKLOG)).keySet()));
        assertEquals(List.of(archived.id()), List.copyOf(ResultsIndex.read(vault.read(Paths.results(yesterday))).keySet()));
        assertEquals(List.of(first.id(), second.id()), PlanIndex.read(vault.read(Paths.PLANS)).get(TODAY));
        assertEquals(List.of(first.id(), second.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(archived.id()), cardIds(closed(yesterday)));
        vault.written.clear();
        repo.synchronize(TODAY);
        assertTrue(vault.written.isEmpty());
    }

    @Test public void syncingLegacyBacklogPreservesOrderAndStoresFilterFields() throws Exception {
        Task after = create("После даты", "Дача", TODAY.plusDays(7), TODAY);
        Task urgent = create("Срочная [задача] | тест", "Дача", TODAY.plusDays(2), null);
        vault.write(Paths.BACKLOG, "# Бэклог\n\n- " + Markdown.wiki(after.id(), after.title())
                + "\n- " + Markdown.wiki(urgent.id(), urgent.title()) + "\n");
        assertThrows(IOException.class, this::reopen);
        repo.synchronize(TODAY);
        assertEquals(List.of(after.id(), urgent.id()), List.copyOf(BacklogIndex.read(vault.read(Paths.BACKLOG)).keySet()));

        vault.readFiles.clear();
        reopen();
        assertEquals(List.of(urgent.id()), ids(board().searchBacklog("", Set.of("Дача"), false)));
        assertTrue(board().urgent(board().card(urgent.id())));
        assertEquals(after.after(), board().card(after.id()).after());
        assertFalse(vault.readFiles.contains(Paths.task(after)));
        assertFalse(vault.readFiles.contains(Paths.task(urgent)));

        Task original = repo.task(urgent.id());
        Task edited = original.edit(original.title(), original.details(), original.motivation(), TODAY.plusDays(14),
                null, "Работа", original.comments(), original.links());
        repo.save(original, edited, null, NOW);
        reopen();
        assertFalse(board().urgent(board().card(urgent.id())));
        assertEquals(List.of(urgent.id()), ids(board().searchBacklog("", Set.of("Работа"), false)));
    }

    @Test public void refreshDoesNotCancelTaskWhoseDeadlineChangedExternally() throws Exception {
        Task expired = create("Срок переносится", Task.ANYWHERE, TODAY.minusDays(1), null);
        Task other = create("Без срока");
        String path = Paths.task(expired);
        vault.write(path, vault.read(path).replace(expired.due().toString(), TODAY.plusDays(2).toString()));
        vault.readFiles.clear();
        reopen();
        assertFalse(vault.readFiles.contains(path));
        assertThrows(IOException.class, () -> repo.refresh(NOW));
        assertFalse(vault.readFiles.contains(Paths.task(other)));
        assertTrue(ClosedIndex.read(vault.read(Paths.CLOSED)).isEmpty());
        repo.synchronize(TODAY);
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
    }

    @Test public void refreshCanCommitExpirationsInBatchesAndResumeFromIndex() throws Exception {
        Task one = create("Истёк первый", Task.ANYWHERE, TODAY.minusDays(1), null);
        Task two = create("Истёк второй", Task.ANYWHERE, TODAY.minusDays(1), null);
        Task keep = create("Ещё есть время", Task.ANYWHERE, TODAY, null);
        reopen();
        assertEquals(2, repo.pendingExpirations(TODAY));
        vault.readFiles.clear();
        assertEquals(new TrackRepository.Refresh(1, 0), repo.refresh(NOW, 1));
        assertEquals(1, repo.pendingExpirations(TODAY));
        assertFalse(vault.readFiles.contains(Paths.task(keep)));
        assertTrue(vault.readFiles.contains(Paths.task(two)));
        assertFalse(vault.readFiles.contains(Paths.task(one)));

        reopen();
        assertEquals(1, repo.pendingExpirations(TODAY));
        assertEquals(new TrackRepository.Refresh(1, 0), repo.refresh(NOW, 1));
        assertEquals(0, repo.pendingExpirations(TODAY));
        assertEquals(Set.of(one.id(), two.id()), ClosedIndex.read(vault.read(Paths.CLOSED)).keySet());
    }

    @Test public void reciprocalChangeLoadsOnlyItsArchivedTarget() throws Exception {
        Task active = create("Открытая");
        Task linked = create("Связанная архивная");
        Task unrelated = create("Другая архивная");
        repo.status(linked.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(unrelated.id(), Task.Status.DONE, TODAY, NOW);
        reopen();
        assertNull(board().task(linked.id()));
        Task updated = active.relate(Task.Relation.RELATED, linked.id(), true);
        vault.readFiles.clear();
        repo.save(active, updated, null, NOW);
        assertTrue(vault.readFiles.contains(Paths.task(linked)));
        assertFalse(vault.readFiles.contains(Paths.task(unrelated)));
        assertEquals(List.of(active.id()), repo.task(linked.id()).linked(Task.Relation.RELATED));

        reopen();
        Task renamed = updated.edit("Новое имя", updated.details(), updated.motivation(), null, null,
                updated.location(), updated.comments(), updated.links());
        repo.save(updated, renamed, null, NOW);
        assertTrue(vault.read(Paths.task(linked)).contains("|Новое имя]]"));
    }

    @Test public void closingImmediatelyCreatesNextTaskAndPlanFromRecordedCompletionDate() throws Exception {
        LocalDate firstDate = TODAY.withDayOfMonth(6);
        LocalDate nextDate = TODAY.withDayOfMonth(31);
        var trigger = new Trigger(UUID.randomUUID(), "Постричься", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 25, firstDate, null);
        repo.saveTrigger(trigger, NOW);
        Task first = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(first.id()), ids(board().planned(firstDate)));
        assertNotNull(vault.read(Paths.plan(firstDate)));

        var closedLater = NOW.withDayOfMonth(8);
        repo.status(first.id(), Task.Status.DONE, firstDate, closedLater);
        var entry = ClosedIndex.read(vault.read(Paths.CLOSED)).get(first.id());
        assertEquals(trigger.id(), entry.trigger());
        assertEquals(firstDate, entry.date());
        assertEquals(new CompletionDates.Entry(firstDate, first.id()),
                CompletionDates.read(vault.read(Paths.COMPLETION_DATES)).get(trigger.id()));
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(closedLater, next.created());
        assertEquals(List.of(next.id()), ids(board().planned(nextDate)));
        assertTrue(vault.read(Paths.plan(nextDate)).contains(Markdown.wiki(next.id(), next.title())));
        assertTrue(next.comments().stream().anyMatch(comment -> comment.text().contains(nextDate.toString())));

        vault.readFiles.clear();
        reopen();
        assertEquals(List.of(nextDate), repo.board(closedLater.toLocalDate()).upcoming(next.id()));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(closedLater));
        assertFalse(vault.readFiles.contains(Paths.COMPLETION_DATES));
        assertEquals(List.of(next.id()), byTrigger(trigger.id()).stream().map(Task::id).toList());
        assertThrows(IOException.class, () -> repo.status(first.id(), Task.Status.OPEN, null, closedLater));
    }

    @Test public void earlyCompletionAndCancellationContinueFromTheirCorrespondingDates() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Досрочный повтор", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY.plusDays(20), null);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        repo.status(first.id(), Task.Status.DONE, TODAY, NOW);
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(next.id()), ids(board().planned(TODAY.plusDays(7))));

        var cancelled = NOW.plusDays(2);
        repo.status(next.id(), Task.Status.CANCELLED, cancelled.toLocalDate(), cancelled);
        var replacement = byTrigger(trigger.id()).get(0);
        assertEquals(trigger.occurrence(TODAY.plusDays(9)), replacement.id());
        assertEquals(List.of(replacement.id()), ids(board().planned(TODAY.plusDays(9))));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(cancelled));
    }

    @Test public void repeatIndexRetainsFivePerTriggerWithoutChangingTheirOriginalHistory() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Регулярная", "Дача", Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        var other = new Trigger(UUID.randomUUID(), trigger.title(), Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        var oneOff = create(trigger.title());
        repo.saveTrigger(trigger, NOW);
        repo.saveTrigger(other, NOW);
        var source = create("Связанная задача");
        var firstId = trigger.occurrence(TODAY);
        repo.save(source, source.relate(Task.Relation.RELATED, firstId, true), null, NOW);
        repo.status(oneOff.id(), Task.Status.DONE, TODAY, NOW);
        var firstOfOther = other.occurrence(TODAY);
        repo.status(firstOfOther, Task.Status.DONE, TODAY, NOW);
        repo.status(firstId, Task.Status.DONE, TODAY, NOW);
        var history = new java.util.LinkedHashMap<String, String>();
        history.put(Paths.task(firstId), vault.files.get(Paths.task(firstId)));
        history.put(Paths.results(TODAY), vault.files.get(Paths.results(TODAY)));

        for (int day = 1; day < 7; day++) {
            var date = TODAY.plusDays(day);
            var id = trigger.occurrence(date);
            repo.status(id, Task.Status.DONE, date, NOW.plusDays(day));
            history.put(Paths.task(id), vault.files.get(Paths.task(id)));
            history.put(Paths.results(date), vault.files.get(Paths.results(date)));
        }
        var primary = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertFalse(vault.entries.containsKey(LEGACY_ARCHIVE));
        var secondId = trigger.occurrence(TODAY.plusDays(1));
        assertEquals(7, primary.size());
        assertTrue(primary.keySet().containsAll(Set.of(oneOff.id(), firstOfOther)));
        assertFalse(primary.containsKey(firstId));
        assertFalse(primary.containsKey(secondId));
        history.forEach((path, content) -> assertEquals(path, content, vault.files.get(path)));

        vault.readFiles.clear();
        vault.listedDirectories.clear();
        var later = NOW.plusDays(7);
        reopen();
        assertEquals(List.of(Paths.ROOT, Paths.TRIGGERS), vault.listedDirectories);
        repo.refresh(later);
        assertFalse(vault.listedDirectories.contains(LEGACY_ARCHIVE));
        assertTrue(vault.readFiles.stream().noneMatch(path -> path.startsWith(LEGACY_ARCHIVE + "/")
                || path.startsWith(Paths.TASKS + "/") || path.endsWith("/Итоги.md")));
        assertEquals(new CalendarCounts.DayCounts(0, 3, 0), calendarCounts(TODAY, later.toLocalDate()));
        repo.taskForEditor(source.id());
        assertEquals(firstId, board().card(firstId).id());
        assertEquals(trigger.title(), board().card(firstId).title());
        var search = ids(board().searchLinks(trigger.title(), source.id(), Set.of()));
        assertFalse(search.contains(firstId));
        assertFalse(search.contains(secondId));
        assertTrue(search.containsAll(Set.of(oneOff.id(), firstOfOther, trigger.occurrence(TODAY.plusDays(6)))));
        repo.openDay(TODAY, later.toLocalDate());
        assertTrue(ids(board().closed(TODAY)).contains(firstId));

        repo.synchronize(later.toLocalDate());
        assertEquals(primary, ClosedIndex.read(vault.read(Paths.CLOSED)));
        history.forEach((path, content) -> assertEquals(path, content, vault.files.get(path)));

        var corrected = trigger.occurrence(TODAY.plusDays(6));
        repo.status(corrected, Task.Status.DONE, TODAY.minusDays(1), later);
        var updated = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(primary.keySet(), updated.keySet());
        assertEquals(TODAY.minusDays(1), updated.get(corrected).date());
        assertEquals(List.of(corrected), ids(closed(TODAY.minusDays(1))));
        repo.status(firstId, Task.Status.DONE, TODAY.plusDays(5), later);
        assertEquals(updated, ClosedIndex.read(vault.read(Paths.CLOSED)));

        repo.synchronize(later.toLocalDate());
        assertEquals(updated, ClosedIndex.read(vault.read(Paths.CLOSED)));

        var added = trigger.occurrence(later.toLocalDate());
        repo.status(added, Task.Status.DONE, TODAY.minusDays(2), later);
        var afterAddition = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(updated.size(), afterAddition.size());
        assertFalse(afterAddition.containsKey(corrected));
        assertEquals(TODAY.minusDays(2), afterAddition.get(added).date());
        assertEquals(List.of(corrected), ids(closed(TODAY.minusDays(1))));
        assertFalse(vault.entries.containsKey(LEGACY_ARCHIVE));

        var external = byTrigger(trigger.id()).get(0);
        var externallyClosed = external.changeStatus(Task.Status.DONE, TODAY.minusDays(3), later.plusMinutes(1));
        vault.write(Paths.task(external), Markdown.task(externallyClosed, UUID::toString));
        repo.synchronize(later.toLocalDate());
        var repaired = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(afterAddition.size(), repaired.size());
        assertFalse(repaired.containsKey(added));
        assertTrue(repaired.containsKey(external.id()));
        assertEquals(List.of(external.id()), ids(closed(TODAY.minusDays(3))));
    }

    @Test public void openingAnOldIndexCompactsRepeatsWithoutReadingTaskOrDayFiles() throws Exception {
        var trigger = UUID.randomUUID();
        var oldIndex = new java.util.LinkedHashMap<UUID, ClosedIndex.Entry>();
        for (int day = 0; day < 7; day++) {
            var time = NOW.plusDays(day);
            var task = Task.create(UUID.randomUUID(), "Старый повтор", Task.ANYWHERE, time, null, trigger);
            repo.save(null, task, null, time);
            repo.status(task.id(), Task.Status.DONE, time.toLocalDate(), time);
            oldIndex.put(task.id(), ClosedIndex.Entry.from(repo.task(task.id())));
        }
        var legacy = ClosedIndex.write(oldIndex).replaceAll(",\"status_changed\":\"[^\"]+\"", "");
        vault.write(Paths.CLOSED, legacy);
        String oldArchivePath = LEGACY_ARCHIVE + "/" + trigger + ".md";
        vault.write(oldArchivePath, "Прежний служебный индекс");
        vault.readFiles.clear();
        vault.listedDirectories.clear();

        reopen();

        assertEquals(List.of(Paths.ROOT, Paths.TRIGGERS), vault.listedDirectories);
        assertTrue(vault.readFiles.stream()
                .noneMatch(path -> path.startsWith(Paths.TASKS + "/") || path.startsWith(Paths.DAYS + "/")));
        assertEquals(5, ClosedIndex.read(vault.read(Paths.CLOSED)).size());
        repo.openDay(TODAY, TODAY.plusDays(7));
        assertEquals("Старый повтор", board().closed(TODAY).get(0).title());
        repo.synchronize(TODAY.plusDays(7));
        assertFalse(vault.listedDirectories.contains(LEGACY_ARCHIVE));
        assertFalse(vault.readFiles.contains(oldArchivePath));
    }

    @Test public void expiredRepeatUsesCancellationDateForTheNextPlan() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Срок повторения", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, 0);
        repo.saveTrigger(trigger, NOW);
        var cancelled = NOW.plusDays(2);
        assertEquals(new TrackRepository.Refresh(1, 1), repo.refresh(cancelled));
        assertEquals(Task.Status.CANCELLED, repo.task(trigger.occurrence(TODAY)).status());
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(TODAY.plusDays(9), next.due());
        assertEquals(List.of(next.id()), ids(board().planned(TODAY.plusDays(9))));
    }

    @Test public void legacyRepeatCanResumeFromStartWhenNoCompletionDateIsAvailable() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Старое закрытие", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 20, TODAY, null);
        for (int day = 0; day < 6; day++) {
            var time = NOW.plusDays(day);
            var task = Task.create(trigger.occurrence(time.toLocalDate()), trigger.title(), Task.ANYWHERE,
                    time, null, trigger.id());
            repo.save(null, task, null, time);
            repo.status(task.id(), day == 0 ? Task.Status.CANCELLED : Task.Status.DUPLICATE,
                    day == 0 ? TODAY.minusDays(1) : time.toLocalDate(), time);
        }
        reopen();
        repo.saveTrigger(trigger, NOW.plusDays(6));
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(trigger.occurrence(TODAY.plusDays(20)), next.id());
        assertEquals(List.of(next.id()), ids(board().planned(TODAY.plusDays(20))));
    }

    @Test public void duplicateRepeatsContinueFromTheSavedCancellationAfterItLeavesSearch() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Повтор с дубликатами", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, null);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        var closed = NOW.plusDays(2);
        repo.status(first.id(), Task.Status.CANCELLED, closed.toLocalDate(), closed);
        for (int i = 1; i <= 6; i++) {
            reopen();
            var active = byTrigger(trigger.id()).get(0);
            assertEquals(trigger.occurrence(closed.toLocalDate().plusWeeks(i)), active.id());
            repo.status(active.id(), Task.Status.DUPLICATE, closed.toLocalDate(), closed.plusMinutes(i));
        }
        var state = CompletionDates.read(vault.read(Paths.COMPLETION_DATES));
        var index = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(new CompletionDates.Entry(closed.toLocalDate(), first.id()), state.get(trigger.id()));
        assertFalse(index.containsKey(first.id()));
        assertEquals(5, index.size());
        var extra = byTrigger(trigger.id()).get(0);
        assertEquals(trigger.occurrence(closed.toLocalDate().plusWeeks(7)), extra.id());

        vault.write(Paths.COMPLETION_DATES, "Повреждённое состояние");
        repo.synchronize(closed.toLocalDate());
        assertEquals(state, CompletionDates.read(vault.read(Paths.COMPLETION_DATES)));
        assertEquals(index, ClosedIndex.read(vault.read(Paths.CLOSED)));
    }

    @Test public void missingOccurrenceUsesTheSavedDateAndChecksActualTaskFile() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Отдельное состояние", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, null);
        var completed = TODAY.minusDays(2);
        var next = completed.plusDays(7);
        var id = trigger.occurrence(next);
        vault.write(Paths.trigger(trigger.id()), Markdown.trigger(trigger));
        var state = new CompletionDates.Entry(completed, UUID.randomUUID());
        vault.write(Paths.COMPLETION_DATES, CompletionDates.write(Map.of(trigger.id(), state)));
        // A phantom row in link search does not occupy a slot or move the repeat anchor.
        var stale = new ClosedIndex.Entry(id, "Устаревший индекс", Task.Status.DONE, TODAY.minusDays(1),
                trigger.id(), null, Task.ANYWHERE, null);
        vault.write(Paths.CLOSED, ClosedIndex.write(Map.of(id, stale)));

        reopen();
        vault.readFiles.clear();
        assertEquals(new TrackRepository.Refresh(0, 1), repo.refresh(NOW));
        assertEquals(List.of(id), ids(board().planned(next)));
        assertEquals(List.of(id), byTrigger(trigger.id()).stream().map(Task::id).toList());
        assertTrue(vault.readFiles.contains(Paths.COMPLETION_DATES));
        assertFalse(vault.readFiles.subList(0, vault.readFiles.indexOf(Paths.COMPLETION_DATES)).contains(Paths.CLOSED));
        assertEquals(Map.of(trigger.id(), state), CompletionDates.read(vault.read(Paths.COMPLETION_DATES)));
    }

    @Test public void cancellationStateSurvivesARefreshBatchWithoutCreatingTheNextTaskYet() throws Exception {
        create("Другая просроченная", Task.ANYWHERE, TODAY, null);
        var trigger = new Trigger(UUID.randomUUID(), "Отмена в пакете", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, 0);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        var now = NOW.plusDays(2);
        assertEquals(new TrackRepository.Refresh(1, 0), repo.refresh(now, 1));
        assertEquals(new CompletionDates.Entry(now.toLocalDate(), first.id()),
                CompletionDates.read(vault.read(Paths.COMPLETION_DATES)).get(trigger.id()));
        assertTrue(byTrigger(trigger.id()).isEmpty());

        reopen();
        assertEquals(new TrackRepository.Refresh(1, 1), repo.refresh(now, 1));
        var date = now.toLocalDate().plusDays(7);
        assertEquals(List.of(trigger.occurrence(date)), ids(board().planned(date)));
    }

    @Test public void updatingTheRecordedClosureAndRemovingTheTriggerUpdatesItsState() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Исправление даты", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, null);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        repo.status(first.id(), Task.Status.DONE, TODAY, NOW);
        var moved = TODAY.minusDays(2);
        repo.status(first.id(), Task.Status.DONE, moved, NOW.plusMinutes(2));
        assertEquals(new CompletionDates.Entry(moved, first.id()),
                CompletionDates.read(vault.read(Paths.COMPLETION_DATES)).get(trigger.id()));
        repo.deleteTrigger(trigger.id());
        assertTrue(CompletionDates.read(vault.read(Paths.COMPLETION_DATES)).isEmpty());
    }

    @Test public void calendarRepeatSkipsAnUnindexedOccurrenceAndIndexWritesRecover() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Проверка индекса", Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        var firstId = trigger.occurrence(TODAY);
        for (int day = 0; day < 6; day++) {
            // Complete these early, so the calendar still starts at the oldest occurrence.
            var time = NOW.plusMinutes(day);
            var id = trigger.occurrence(TODAY.plusDays(day));
            var task = Task.create(id, trigger.title(), Task.ANYWHERE, time, null, trigger.id());
            repo.save(null, task, null, time);
            if (day == 5) vault.failing = Paths.CLOSED;
            if (day < 5) repo.status(id, Task.Status.DONE, TODAY, time);
            else assertThrows(IOException.class, () -> repo.status(id, Task.Status.DONE, TODAY, time));
        }

        assertNotNull(vault.payload);
        vault.failing = null;
        reopen();
        assertNull(vault.payload);
        var indexed = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(5, indexed.size());
        assertFalse(indexed.containsKey(firstId));
        assertEquals(6, ResultsIndex.read(vault.read(Paths.results(TODAY))).size());
        repo.saveTrigger(trigger, NOW.plusMinutes(6));
        var nextId = trigger.occurrence(TODAY.plusDays(6));
        assertEquals(nextId, byTrigger(trigger.id()).get(0).id());
        assertEquals(Task.Status.DONE, repo.task(firstId).status());
    }

    @Test public void removedLocationFallsBackForRepeatsOutsideTheIndex() throws Exception {
        var trigger = UUID.randomUUID();
        UUID firstId = null;
        for (int day = 0; day < 6; day++) {
            var time = NOW.plusDays(day);
            var task = Task.create(UUID.randomUUID(), "Повтор на даче", "Дача", time, null, trigger);
            repo.save(null, task, null, time);
            repo.status(task.id(), Task.Status.DONE, time.toLocalDate(), time);
            if (day == 0) firstId = task.id();
        }
        assertFalse(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(firstId));
        reopen();
        repo.locations(List.of(Task.ANYWHERE));
        assertEquals(Task.ANYWHERE, repo.task(firstId).location());
        repo.synchronize(TODAY.plusDays(6));
        var id = firstId;
        assertEquals(Task.ANYWHERE, Markdown.task(id, vault.read(Paths.task(id))).location());
        assertFalse(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(id));
    }

    @Test public void refreshCreatesMissingLegacyTriggerWithTodayAsTheEarliestPlan() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Пропущенный старт", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY.minusDays(3), 4);
        vault.write(Paths.trigger(trigger.id()), Markdown.trigger(trigger));
        reopen();
        assertEquals(new TrackRepository.Refresh(0, 1), repo.refresh(NOW));
        var task = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(task.id()), ids(board().planned(TODAY)));
        assertEquals(TODAY.plusDays(4), task.due());
        assertNull(vault.read(Paths.plan(trigger.start())));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
    }

    @Test public void succeedingOccurrenceAndPlanRecoverTogetherAfterFailedWrite() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Проверка восстановления", Task.ANYWHERE, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 5, TODAY, null);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        LocalDate target = TODAY.plusDays(5);
        vault.failing = Paths.plan(target);
        assertThrows(IOException.class, () -> repo.status(first.id(), Task.Status.DONE, TODAY, NOW));
        assertNotNull(vault.payload);
        vault.failing = null;
        reopen();
        assertNull(vault.payload);
        assertEquals(Task.Status.DONE, repo.task(first.id()).status());
        assertEquals(new CompletionDates.Entry(TODAY, first.id()),
                CompletionDates.read(vault.read(Paths.COMPLETION_DATES)).get(trigger.id()));
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(next.id()), ids(board().planned(target)));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
    }

    @Test public void triggerCopiesOptionalMarkdownIntoNewOccurrencesOnly() throws Exception {
        var id = UUID.randomUUID();
        var trigger = new Trigger(id, "Проверка шаблона", "Дача", Trigger.Mode.CALENDAR, Trigger.Unit.DAYS,
                1, TODAY, null, "- Первая строка\n- Вторая строка", "Причина\n\nЕщё причина\n");
        repo.saveTrigger(trigger, NOW);
        reopen();
        assertEquals(trigger, board().triggers.get(0));
        repo.locations(List.of(Task.ANYWHERE));
        assertEquals(trigger.details(), board().triggers.get(0).details());
        assertEquals(trigger.motivation(), board().triggers.get(0).motivation());

        repo.refresh(NOW);
        Task first = byTrigger(id).get(0);
        assertEquals(trigger.details(), first.details());
        assertEquals(trigger.motivation(), first.motivation());

        repo.saveTrigger(new Trigger(id, trigger.title(), Task.ANYWHERE, trigger.mode(), trigger.unit(),
                trigger.interval(), trigger.start(), null, "Другие детали", ""), NOW);
        repo.status(first.id(), Task.Status.DONE, TODAY, NOW);
        reopen();
        assertEquals(trigger.details(), repo.task(first.id()).details());
        assertEquals(trigger.motivation(), repo.task(first.id()).motivation());
        repo.refresh(NOW.plusDays(1));
        Task second = byTrigger(id).get(0);
        assertEquals("Другие детали", second.details());
        assertEquals("", second.motivation());
    }

    @Test public void triggerSetsAfterUsingActualCreationDateForBothModes() throws Exception {
        var creation = NOW.plusDays(2);
        var createdOn = creation.toLocalDate();
        for (var mode : Trigger.Mode.values()) {
            var id = UUID.randomUUID();
            var trigger = new Trigger(id, "Отложить " + mode, "Дача", mode, Trigger.Unit.DAYS,
                    7, TODAY, null, 2, "", "");
            repo.saveTrigger(trigger, creation);
            reopen();
            assertEquals(trigger, board().triggers.stream().filter(value -> value.id().equals(id)).findFirst().orElseThrow());

            repo.refresh(creation);
            var first = repo.task(trigger.occurrence(TODAY));
            assertEquals(creation, first.created());
            assertEquals(createdOn.plusDays(1), first.after());
            assertTrue(repo.board(first.after()).searchBacklog(first.title(), Set.of(), false).isEmpty());
            assertEquals(List.of(first.id()),
                    ids(repo.board(first.after().plusDays(1)).searchBacklog(first.title(), Set.of(), false)));

            var changed = new Trigger(id, trigger.title(), "Дача", mode, Trigger.Unit.DAYS,
                    7, TODAY, null, 1, "", "");
            repo.saveTrigger(changed, creation);
            repo.status(first.id(), Task.Status.DONE, createdOn, creation);
            LocalDate nextSlot = mode == Trigger.Mode.CALENDAR ? TODAY.plusDays(7) : createdOn.plusDays(7);
            var next = repo.task(changed.occurrence(nextSlot));
            assertEquals(createdOn, next.after());
            assertTrue(repo.board(createdOn).searchBacklog(next.title(), Set.of(), true).isEmpty());
            assertEquals(List.of(next.id()),
                    ids(repo.board(createdOn.plusDays(1)).searchBacklog(next.title(), Set.of(), true)));
            assertEquals(List.of(next.id()), ids(board().planned(nextSlot)));
            assertEquals(first.after(), repo.task(first.id()).after());
        }
    }

    @Test public void zeroAndBlankTriggerDelaysShowTasksOnCreationDay() throws Exception {
        var zero = new Trigger(UUID.randomUUID(), "Нулевой отступ", Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null, 0, "", "");
        var blank = new Trigger(UUID.randomUUID(), "Пустой отступ", Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        repo.saveTrigger(zero, NOW);
        repo.saveTrigger(blank, NOW);
        reopen();
        repo.refresh(NOW);
        var zeroId = zero.occurrence(TODAY);
        var blankId = blank.occurrence(TODAY);
        assertNull(repo.task(zeroId).after());
        assertNull(repo.task(blankId).after());
        assertEquals(Set.of(zeroId, blankId), Set.copyOf(ids(board().searchBacklog("", Set.of(), true))));
    }

    @Test public void initialVaultStartsWithoutTriggersAndRejectsForeignFiles() throws Exception {
        assertTrue(board().triggers.isEmpty());
        assertTrue(vault.children(Paths.TRIGGERS).isEmpty());
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
        assertTrue(board().searchBacklog("", Set.of(), false).isEmpty());
        vault.write("Tracker/чужая заметка.md", "Содержимое");
        reopen();
        assertThrows(IOException.class, () -> repo.synchronize(TODAY));
        assertEquals("Содержимое", vault.read("Tracker/чужая заметка.md"));
    }

    @Test public void ignoresSyncthingConflictCopiesWithoutReadingOrDeletingThem() throws Exception {
        Task original = create("Задача");
        String base = Paths.task(original).replaceFirst("\\.md$", "");
        String conflict = base + ".sync-conflict-20261204-201212-ABCDEFG.md";
        String repeated = base + ".sync-conflict-20261204-201212-ABCDEFG.sync-conflict-20261205-083000.md";
        String dayCopy = Paths.plan(TODAY).replace("План.md", "План.sync-conflict-mine.md");
        String chronologyCopy = Paths.DAYS + "/sync-conflict-top";
        var copies = List.of(conflict, repeated, dayCopy, chronologyCopy, Paths.ROOT + "/Бэклог.sync-conflict.txt",
                Paths.TASKS + "/SYNC-CONFLICT.txt", Paths.TRIGGERS + "/sync-conflict.txt");
        for (String file : copies) vault.write(file, "Неполная конфликтная копия");
        vault.readFiles.clear();
        reopen();
        assertEquals(original, repo.task(original.id()));
        for (String file : copies) {
            assertFalse(vault.readFiles.contains(file));
            assertEquals("Неполная конфликтная копия", vault.read(file));
        }

        vault.write(Paths.DAYS + "/посторонний файл.md", "Посторонний файл");
        reopen();
        assertThrows(IOException.class, () -> repo.synchronize(TODAY));
    }

    @Test public void changingNotesKeepsMarkdownBodyAndReciprocalLinks() throws Exception {
        Task parent = create("Корпус");
        Task child = create("Подзадача | [вики]");
        Task related = create("Другая задача");
        var comment = new Task.Comment(UUID.randomUUID(), NOW, "Комментарий\n<!-- obstrack:details -->", false);
        var linked = parent.edit(parent.title(), "    Markdown code\n\n## Заголовок\n",
                "Причина", null, null, parent.location(), List.of(comment),
                Map.of(Task.Relation.CHILDREN, List.of(child.id()),
                        Task.Relation.RELATED, List.of(related.id()), Task.Relation.DUPLICATES, List.of(child.id())));
        repo.save(parent, linked, TODAY, NOW);
        reopen();
        linked = repo.task(parent.id());
        assertEquals("    Markdown code\n\n## Заголовок\n", linked.details());
        assertTrue(linked.comments().contains(comment));
        assertEquals(List.of(parent.id()), repo.task(child.id()).linked(Task.Relation.PARENTS));
        assertEquals(List.of(parent.id()), repo.task(child.id()).linked(Task.Relation.DUPLICATED_BY));
        assertEquals(List.of(parent.id()), repo.task(related.id()).linked(Task.Relation.RELATED));
        Task renamed = linked.edit("Переименовано", linked.details(), linked.motivation(), null,
                null, linked.location(), List.of(), Map.of(Task.Relation.CHILDREN, List.of(child.id())));
        repo.save(linked, renamed, null, NOW);
        assertTrue(vault.read(Paths.task(child)).contains("|Переименовано]]"));
        assertTrue(vault.read(Paths.plan(TODAY)).contains("|Корпус]]"));
        repo.openDay(TODAY, TODAY);
        assertTrue(vault.read(Paths.plan(TODAY)).contains("|Переименовано]]"));
        reopen();
        assertEquals(List.of(), repo.task(related.id()).linked(Task.Relation.RELATED));
        assertEquals(List.of(), repo.task(child.id()).linked(Task.Relation.DUPLICATED_BY));
        assertEquals(List.of("Заголовок изменён\nБыло:\nКорпус\nСтало:\nПереименовано"),
                repo.task(parent.id()).comments().stream().map(Task.Comment::text).toList());
    }

    @Test public void dayPlansStaySeparateAndCustomCloseMovesOnlyResult() throws Exception {
        Task one = create("Первая");
        Task two = create("Вторая");
        var tomorrow = TODAY.plusDays(1);
        repo.schedule(one.id(), TODAY, true, NOW);
        repo.schedule(two.id(), TODAY, true, NOW);
        repo.schedule(one.id(), tomorrow, true, NOW);
        repo.move(two.id(), one.id(), TODAY);
        assertEquals(List.of(two.id(), one.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(one.id()), ids(board().planned(tomorrow)));
        assertEquals(List.of(), board().planned(TODAY.plusDays(2)));
        repo.status(one.id(), Task.Status.DONE, tomorrow, NOW);
        reopen();
        var closed = repo.task(one.id());
        assertEquals(4, closed.comments().size());
        assertTrue(closed.comments().get(0).statusChange());
        assertEquals(List.of(), closed(TODAY));
        assertEquals(List.of(one.id()), cardIds(closed(tomorrow)));
        assertEquals(List.of(two.id()), ids(board().planned(TODAY)));
        repo.status(one.id(), Task.Status.CANCELLED, TODAY, NOW.plusMinutes(1));
        assertEquals(List.of(), closed(tomorrow));
        assertEquals(List.of(one.id()), cardIds(closed(TODAY)));
        repo.status(one.id(), Task.Status.OPEN, null, NOW.plusMinutes(2));
        reopen();
        assertEquals(List.of(), closed(TODAY));
        assertEquals(List.of(two.id(), one.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(TODAY, tomorrow), board().upcoming(one.id()));
    }

    @Test public void backlogCombinesPrefixFuzzyPlaceDateAndUrgency() throws Exception {
        Task fuzzy = create("Большой рюкзак");
        Task prefix = create("Рюкзак синий");
        Task urgent = create("Рюкзак новый", "Дача", TODAY.plusDays(7), null);
        Task eightDays = create("Рюкзак через восемь дней", "Дача", TODAY.plusDays(8), null);
        Task hidden = create("Рюкзак скрытый", "Дача", null, TODAY);
        Task after = create("Рюкзак доступный", "Дача", null, TODAY.minusDays(1));
        assertEquals(List.of(urgent.id(), after.id(), eightDays.id(), prefix.id(), fuzzy.id()),
                ids(board().searchBacklog("рюкзак", Set.of(), false)));
        assertEquals(List.of(urgent.id(), after.id(), eightDays.id()), ids(board().searchBacklog("рюкзак", Set.of("Дача"), false)));
        assertFalse(board().urgent(board().card(eightDays.id())));
        assertFalse(ids(board().searchBacklog("", Set.of(), false)).contains(hidden.id()));
        repo.move(prefix.id(), null, null);
        assertEquals(prefix.id(), board().searchBacklog("", Set.of(), false).get(1).id());
    }

    @Test public void newTaskStartsOpenAndAddingItToTodayDoesNotCloseOrDuplicateIt() throws Exception {
        Task task = Task.create(UUID.randomUUID(), "Добавить на сегодня", "Любое", NOW, null, null);
        for (Task.Status status : List.of(Task.Status.DONE, Task.Status.CANCELLED, Task.Status.DUPLICATE)) {
            assertThrows(IOException.class, () -> repo.save(null, task.changeStatus(status, TODAY, NOW), TODAY, NOW));
        }
        assertNull(board().task(task.id()));
        repo.save(null, task, null, NOW);
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(task.id(), TODAY, true, NOW);
        reopen();
        assertEquals(Task.Status.OPEN, repo.task(task.id()).status());
        assertEquals(List.of(task.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(task.id()), ids(board().searchBacklog(task.title(), Set.of(), true)));
        assertTrue(closed(TODAY).isEmpty());
    }

    @Test public void rescheduleMovesOnlyTheSelectedPlanAndHonorsDeadline() throws Exception {
        LocalDate target = TODAY.plusDays(2);
        LocalDate other = TODAY.plusDays(1);
        Task task = create("Перенос", Task.ANYWHERE, target, null);
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(task.id(), other, true, NOW);

        assertThrows(IOException.class, () -> repo.reschedule(task.id(), TODAY, TODAY.minusDays(1), NOW));
        assertThrows(IOException.class, () -> repo.reschedule(task.id(), TODAY, target.plusDays(1), NOW));
        assertEquals(List.of(task.id()), ids(board().planned(TODAY)));

        repo.reschedule(task.id(), TODAY, target, NOW.plusMinutes(1));
        reopen();
        assertNull(vault.read(Paths.plan(TODAY)));
        assertEquals(List.of(other, target), board().upcoming(task.id()));
        assertEquals("Задача запланирована на " + target, repo.task(task.id()).comments().get(0).text());
    }

    @Test public void editorUsesTheOpenedPlanAndMovesOrClearsOnlyThatDate() throws Exception {
        Task task = create("Запланированная");
        LocalDate tomorrow = TODAY.plusDays(1);
        LocalDate later = TODAY.plusDays(2);
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(task.id(), tomorrow, true, NOW);
        assertEquals(tomorrow, board().preferredPlan(task.id(), tomorrow, TODAY));
        assertEquals(TODAY, board().preferredPlan(task.id(), null, TODAY));
        assertEquals(tomorrow, board().preferredPlan(task.id(), TODAY, tomorrow));
        vault.written.clear();
        Task current = repo.task(task.id());
        repo.save(current, current, tomorrow, tomorrow, NOW);
        assertTrue(vault.written.isEmpty());

        repo.save(current, current, tomorrow, later, NOW);
        reopen();
        assertEquals(List.of(TODAY, later), board().upcoming(task.id()));
        assertTrue(board().planned(tomorrow).isEmpty());

        current = repo.task(task.id());
        repo.save(current, current, later, null, NOW);
        reopen();
        assertEquals(List.of(TODAY), board().upcoming(task.id()));
    }

    @Test public void schedulingCannotPassDeadlineButAllowsDeadlineDay() throws Exception {
        LocalDate due = TODAY.plusDays(2);
        Task task = create("Задача со сроком", Task.ANYWHERE, due, null);
        assertThrows(IOException.class, () -> repo.schedule(task.id(), due.plusDays(1), true, NOW));
        repo.schedule(task.id(), due, true, NOW);
        assertEquals(List.of(task.id()), ids(board().planned(due)));

        Task planned = repo.task(task.id());
        var changed = planned.edit(planned.title(), planned.details(), planned.motivation(), TODAY, planned.after(),
                planned.location(), planned.comments(), planned.links());
        assertThrows(IOException.class, () -> repo.save(planned, changed, due, due, NOW));
        assertEquals(due, repo.task(task.id()).due());

        Task expired = create("Просроченная", Task.ANYWHERE, TODAY.minusDays(1), null);
        assertThrows(IOException.class, () -> repo.schedule(expired.id(), TODAY, true, NOW));
        assertTrue(board().planned(TODAY).isEmpty());
    }

    @Test public void plannedFilterIncludesTodayAndFutureButNotHistoricalPlans() throws Exception {
        Task morning = create("План утром", "Дача", null, null);
        Task future = create("План потом", "Дача", null, null);
        Task old = create("План вчера", "Дача", null, null);
        Task elsewhere = create("План дома");
        var yesterday = TODAY.minusDays(1);
        var tomorrow = TODAY.plusDays(1);
        repo.schedule(old.id(), yesterday, true, NOW.minusDays(1));
        repo.schedule(morning.id(), TODAY, true, NOW);
        repo.save(future, future, tomorrow, NOW);
        repo.schedule(elsewhere.id(), tomorrow, true, NOW);
        assertEquals(List.of(future.id(), morning.id()),
                ids(board().searchBacklog("План", Set.of("Дача"), true)));
        assertEquals(List.of(old.id()), ids(board().searchBacklog("План", Set.of("Дача"), false)));
        assertEquals(new CalendarCounts.DayCounts(2, 0, 0), calendarCounts(tomorrow, TODAY));

        Task futurePlanned = repo.task(future.id());
        assertThrows(IOException.class, () -> repo.save(futurePlanned, futurePlanned, yesterday, NOW));
        assertThrows(IOException.class, () -> repo.schedule(future.id(), yesterday, true, NOW));
        repo.schedule(old.id(), yesterday, false, NOW);
        assertTrue(board().planned(yesterday).isEmpty());

        repo.status(future.id(), Task.Status.DONE, yesterday, NOW);
        repo.status(old.id(), Task.Status.CANCELLED, yesterday, NOW);
        repo.status(elsewhere.id(), Task.Status.DUPLICATE, yesterday, NOW);
        reopen();
        assertEquals(new CalendarCounts.DayCounts(0, 1, 2), calendarCounts(yesterday, TODAY));
        assertEquals(new CalendarCounts.DayCounts(0, 0, 0), calendarCounts(tomorrow, TODAY));
        assertEquals(new CalendarCounts.DayCounts(1, 0, 0), calendarCounts(TODAY, TODAY));
        assertEquals(List.of(morning.id()), ids(board().searchBacklog("", Set.of(), true)));
    }

    @Test public void expiredPlansPruneEmptyDaysAndAncestorsButKeepRemainingFiles() throws Exception {
        Task active = create("Планы для очистки");
        LocalDate old = TODAY.minusYears(1);
        LocalDate withFile = TODAY.minusDays(1);
        repo.schedule(active.id(), old, true, NOW.minusYears(1));
        repo.schedule(active.id(), withFile, true, NOW.minusDays(1));
        String syncCopy = Paths.day(withFile) + "/План.sync-conflict-тест.md";
        vault.write(syncCopy, "Конфликтная копия");

        repo.refresh(NOW);
        assertNull(vault.read(Paths.plan(old)));
        assertNull(vault.children(Paths.day(old)));
        assertNull(vault.children(Paths.DAYS + "/" + old.getYear()));
        assertNotNull(vault.children(Paths.DAYS));
        assertNull(vault.read(Paths.plan(withFile)));
        assertEquals("Конфликтная копия", vault.read(syncCopy));
        assertEquals(Task.Status.OPEN, repo.task(active.id()).status());
    }

    @Test public void manualSyncRemovesPreviouslyEmptyBranchesAndPreservesResults() throws Exception {
        LocalDate old = TODAY.minusYears(1);
        var yesterday = TODAY.minusDays(1);
        vault.mkdirs(Paths.day(old));
        vault.mkdirs(Paths.day(old.minusDays(1)));
        vault.mkdirs(Paths.DAYS + "/2024/2");
        Task completed = create("Есть итоги");
        repo.status(completed.id(), Task.Status.DONE, yesterday, NOW);
        String result = vault.read(Paths.results(yesterday));

        repo.refresh(NOW);
        assertNotNull(vault.children(Paths.day(old)));
        repo.synchronize(TODAY);
        assertNull(vault.children(Paths.day(old)));
        assertNull(vault.children(Paths.DAYS + "/" + old.getYear()));
        assertNull(vault.children(Paths.DAYS + "/2024"));
        assertNotNull(vault.children(Paths.DAYS));
        assertEquals(result, vault.read(Paths.results(yesterday)));
        assertEquals(List.of(completed.id()), cardIds(closed(yesterday)));
    }

    @Test public void interruptedPruningResumesAndRechecksFolderContents() throws Exception {
        Task active = create("План для восстановления");
        LocalDate old = TODAY.minusYears(1);
        LocalDate other = old.minusDays(1);
        repo.schedule(active.id(), old, true, NOW.minusYears(1));
        repo.schedule(active.id(), other, true, NOW.minusYears(1).minusDays(1));
        vault.failingDirectory = Paths.day(old);
        assertThrows(IOException.class, () -> repo.refresh(NOW));
        assertNotNull(vault.payload);
        assertNull(vault.read(Paths.plan(old)));

        String file = Paths.day(old) + "/Новый.sync-conflict.md";
        vault.write(file, "Появился при синхронизации");
        vault.failingDirectory = null;
        reopen();
        assertNull(vault.payload);
        assertEquals("Появился при синхронизации", vault.read(file));
        assertNull(vault.children(Paths.day(other)));
        assertNotNull(vault.children(Paths.DAYS + "/" + old.getYear()));
    }

    @Test public void refreshDeletesOnlyOldPlansAndKeepsBackdatedCompletion() throws Exception {
        Task active = create("Старая открытая");
        Task completed = create("Сделана задним числом");
        LocalDate yesterday = TODAY.minusDays(1);
        repo.schedule(active.id(), yesterday, true, NOW.minusDays(1));
        repo.schedule(active.id(), TODAY, true, NOW);
        repo.status(completed.id(), Task.Status.DONE, yesterday, NOW);
        String result = vault.read(Paths.results(yesterday));
        assertTrue(result.contains(completed.id().toString()));

        repo.refresh(NOW);
        reopen();
        assertNull(vault.read(Paths.plan(yesterday)));
        assertNotNull(vault.read(Paths.plan(TODAY)));
        assertEquals(result, vault.read(Paths.results(yesterday)));
        assertEquals(List.of(completed.id()), cardIds(closed(yesterday)));
        assertEquals(Task.Status.OPEN, repo.task(active.id()).status());

        var stored = repo.task(completed.id());
        var event = stored.comments().get(0);
        assertEquals(NOW, event.date());
        assertTrue(event.text().contains("Выполнено задним числом: " + yesterday));
        var adjusted = stored.changeStatus(Task.Status.DONE, yesterday.minusDays(1), NOW);
        repo.save(stored, adjusted, null, NOW);
        assertNull(vault.read(Paths.results(yesterday)));
        assertTrue(repo.task(completed.id()).comments().get(0).text().contains(
                "Выполнено задним числом: " + yesterday.minusDays(1)));
    }

    @Test public void readsLegacyCommentsNewestFirstAndKeepsThatOrderWhenSaved() throws Exception {
        Task active = create("Старая заметка");
        repo.schedule(active.id(), TODAY, true, NOW);
        String path = Paths.task(active);
        String marker = "<!-- obstrack:comments-newest-first -->\n";
        String markdown = vault.read(path).replace(marker, "");
        String commentStart = "<!-- obstrack:comment ";
        int first = markdown.indexOf(commentStart);
        int second = markdown.indexOf(commentStart, first + commentStart.length());
        vault.write(path, markdown.substring(0, first) + markdown.substring(second)
                + markdown.substring(first, second));

        reopen();
        var legacy = repo.task(active.id());
        assertEquals(List.of("Задача запланирована на " + TODAY, "Задача создана"),
                legacy.comments().stream().map(Task.Comment::text).toList());

        var latest = legacy.comment(NOW.plusMinutes(1), "Новый комментарий");
        repo.save(legacy, latest, null, NOW.plusMinutes(1));
        String saved = vault.read(path);
        assertTrue(saved.indexOf("Новый комментарий") < saved.indexOf("Задача запланирована"));
        assertTrue(saved.indexOf("Задача запланирована") < saved.indexOf("Задача создана"));
        reopen();
        assertEquals(latest.comments(), repo.task(active.id()).comments());
    }

    @Test public void savesDatedHistoryAndRepairsAliasesOnlyForTheOpenedDay() throws Exception {
        LocalDate tomorrow = TODAY.plusDays(1);
        Task draft = Task.create(UUID.randomUUID(), "Первый заголовок", Task.ANYWHERE, NOW, null, null);
        repo.save(null, draft, TODAY, NOW);
        repo.schedule(draft.id(), tomorrow, true, NOW.plusMinutes(1));
        repo.schedule(draft.id(), tomorrow, true, NOW.plusMinutes(2));
        var current = repo.task(draft.id());
        assertEquals(List.of("Задача запланирована на " + tomorrow, "Задача запланирована на " + TODAY,
                        "Задача создана"),
                current.comments().stream().map(Task.Comment::text).toList());
        assertEquals(List.of(NOW.plusMinutes(1), NOW, NOW),
                current.comments().stream().map(Task.Comment::date).toList());

        var formerlyScheduled = vault.read(Paths.plan(tomorrow)).replace("\n", "\r\n");
        vault.write(Paths.plan(tomorrow), formerlyScheduled);
        reopen();
        var changes = current.edit("Заголовок $2", "Строка 1\nСтрока 2", "Причина", null, null,
                current.location(), current.comments(), current.links());
        vault.written.clear();
        repo.save(current, changes, null, NOW.plusMinutes(3));
        assertEquals(List.of(Paths.task(current), Paths.BACKLOG), vault.written);
        assertEquals(formerlyScheduled, vault.read(Paths.plan(tomorrow)));
        repo.openDay(tomorrow, TODAY);
        assertEquals(formerlyScheduled.replace("Первый заголовок", "Заголовок $2"),
                vault.read(Paths.plan(tomorrow)));
        assertTrue(vault.read(Paths.plan(TODAY)).contains("|Первый заголовок]]"));
        vault.written.clear();
        repo.openDay(tomorrow, TODAY);
        assertTrue(vault.written.isEmpty());

        reopen();
        var saved = repo.task(current.id());
        assertEquals(NOW, saved.created());
        assertEquals(List.of("Мотивация изменена\nБыло:\n—\nСтало:\nПричина",
                        "Детали реализации изменены\nБыло:\n—\nСтало:\nСтрока 1\nСтрока 2",
                        "Заголовок изменён\nБыло:\nПервый заголовок\nСтало:\nЗаголовок $2"),
                saved.comments().subList(0, 3).stream().map(Task.Comment::text).toList());
        assertTrue(saved.comments().subList(0, 3).stream()
                .allMatch(comment -> comment.date().equals(NOW.plusMinutes(3))));
        repo.save(saved, saved, null, NOW.plusMinutes(4));
        assertEquals(saved, repo.task(saved.id()));

        var otherCreationDate = new Task(saved.id(), saved.title(), saved.details(), saved.motivation(), saved.status(),
                NOW.minusDays(1), saved.statusChanged(), saved.closedOn(), saved.due(), saved.after(),
                saved.location(), saved.trigger(), saved.comments(), saved.links());
        assertThrows(IOException.class, () -> repo.save(saved, otherCreationDate, null, NOW));
    }

    @Test public void whenDayBecomesHistoricalOnlySolvedTasksAppearWithoutReloading() throws Exception {
        Task planned = create("Не выполнена");
        Task solved = create("Выполнена");
        Task cancelled = create("Отменена");
        Task duplicate = create("Дубликат");
        repo.schedule(planned.id(), TODAY, true, NOW);
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        repo.status(duplicate.id(), Task.Status.DUPLICATE, TODAY, NOW);
        Board snapshot = board();

        var current = snapshot.dayView(TODAY, TODAY);
        assertEquals(List.of(planned.id()), ids(current.planned()));
        assertEquals(3, current.finished().size());

        var past = snapshot.dayView(TODAY, TODAY.plusDays(1));
        assertTrue(past.past());
        assertTrue(past.planned().isEmpty());
        assertEquals(List.of(solved.id()), cardIds(past.finished()));
        assertEquals(new CalendarCounts.DayCounts(0, 1, 2), calendarCounts(TODAY, TODAY.plusDays(1)));
    }

    @Test public void calendarTodayIncludesOpenPlansAndBothClosedCounts() throws Exception {
        Task planned = create("В плане");
        Task solved = create("Сегодня решена");
        Task cancelled = create("Сегодня отменена");
        repo.schedule(planned.id(), TODAY, true, NOW);
        repo.schedule(solved.id(), TODAY, true, NOW);
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        reopen();
        assertEquals(new CalendarCounts.DayCounts(1, 1, 1), calendarCounts(TODAY, TODAY));
    }

    @Test public void calendarReadsOnlyTheRequestedDayAndUsesStatusesWithoutTheArchive() throws Exception {
        Task active = create("Открытая задача из плана");
        Task solved = create("Закрытая задача из плана");
        Task other = create("Отменённая задача");
        repo.schedule(solved.id(), TODAY, true, NOW);
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(other.id(), Task.Status.CANCELLED, TODAY, NOW);

        // A daily file synchronized from outside is counted even before the plan index is refreshed.
        vault.write(Paths.plan(TODAY), Markdown.index("План", List.of(active.id(), solved.id()),
                id -> id.equals(active.id()) ? active.title() : solved.title()));
        vault.delete(Paths.CLOSED);
        vault.delete(Paths.task(solved));
        vault.delete(Paths.task(other));
        vault.listedDirectories.clear();
        vault.readFiles.clear();

        assertEquals(new CalendarCounts.DayCounts(1, 1, 1), calendarCounts(TODAY, TODAY));
        assertEquals(List.of(Paths.day(TODAY)), vault.listedDirectories);
        assertEquals(List.of(Paths.plan(TODAY), Paths.BACKLOG, Paths.results(TODAY)), vault.readFiles);
        vault.readFiles.clear();
        assertEquals(new CalendarCounts.DayCounts(0, 0, 0), calendarCounts(TODAY.plusMonths(1), TODAY));
        assertTrue(vault.readFiles.isEmpty());
    }

    @Test public void synchronizingLegacyResultsAddsStatusesWithoutChangingOrder() throws Exception {
        Task solved = create("Выполнена <!-- obstrack:status");
        Task cancelled = create("Отменена");
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        vault.write(Paths.results(TODAY), Markdown.index(ResultsIndex.HEADING, List.of(solved.id(), cancelled.id()),
                id -> id.equals(solved.id()) ? solved.title() : cancelled.title()));
        reopen();
        vault.readFiles.clear();

        assertEquals(new CalendarCounts.DayCounts(0, 0, 0, true), calendarCounts(TODAY, TODAY));
        assertEquals(List.of(Paths.results(TODAY)), vault.readFiles);

        repo.synchronize(TODAY);
        var entries = ResultsIndex.read(vault.read(Paths.results(TODAY)));
        assertEquals(List.of(solved.id(), cancelled.id()), List.copyOf(entries.keySet()));
        assertEquals(Task.Status.DONE, entries.get(solved.id()).status());
        assertEquals(Task.Status.CANCELLED, entries.get(cancelled.id()).status());
        assertEquals(new CalendarCounts.DayCounts(0, 1, 1), calendarCounts(TODAY, TODAY));
    }

    @Test public void changingStatusOnTheSameDayUpdatesResultsAndRenamingKeepsTheStatus() throws Exception {
        Task item = create("Старая подпись");
        repo.status(item.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(item.id(), Task.Status.DUPLICATE, TODAY, NOW.plusMinutes(1));
        assertEquals(new CalendarCounts.DayCounts(0, 0, 1), calendarCounts(TODAY, TODAY));

        Task stored = repo.task(item.id());
        var due = TODAY.plusDays(2);
        Task renamed = stored.edit("Новая подпись", stored.details(), stored.motivation(), due, stored.after(),
                "Дача", stored.comments(), stored.links());
        repo.save(stored, renamed, null, NOW.plusMinutes(2));
        String oldResults = vault.read(Paths.results(TODAY));
        assertTrue(oldResults.contains("|Старая подпись]]"));

        repo.openDay(TODAY, TODAY);
        String newResults = vault.read(Paths.results(TODAY));
        assertTrue(newResults.contains("|Новая подпись]]"));
        var entry = ResultsIndex.read(newResults).get(item.id());
        assertEquals(Task.Status.DUPLICATE, entry.status());
        assertEquals(due, entry.due());
        assertEquals("Дача", entry.location());
    }

    @Test public void linkSearchFindsClosedExactMatchesAheadOfOpenPrefixes() throws Exception {
        Task source = create("Источник");
        Task target = create("Цель");
        repo.status(target.id(), Task.Status.DONE, TODAY, NOW);
        for (int i = 0; i < 31; i++) create("Цель " + i);
        reopen();
        assertEquals(target.id(), board().searchLinks("Цель", source.id(), Set.of()).get(0).id());
        var remaining = board().searchLinks("Цель", source.id(), Set.of(target.id()));
        assertEquals(30, remaining.size());
        assertFalse(cardIds(remaining).contains(target.id()));
    }

    @Test public void expiredClosedTaskCannotReopenThroughQuickActionOrEditor() throws Exception {
        Task task = create("Просроченная", "Дача", TODAY, null);
        var tomorrow = NOW.plusDays(1);
        repo.refresh(tomorrow);
        reopen();
        Task closed = repo.task(task.id());
        assertEquals(Task.Status.CANCELLED, closed.status());
        assertThrows(IOException.class, () -> repo.status(task.id(), Task.Status.OPEN, null, tomorrow));
        Task withoutDeadline = closed.edit(closed.title(), closed.details(), closed.motivation(), null,
                closed.after(), closed.location(), closed.comments(), closed.links());
        assertThrows(IOException.class, () -> repo.save(closed,
                withoutDeadline.changeStatus(Task.Status.OPEN, null, tomorrow), null, tomorrow));
        assertThrows(IOException.class, () -> repo.save(closed, withoutDeadline, null, tomorrow));
        for (Task.Status status : List.of(Task.Status.DONE, Task.Status.DUPLICATE))
            assertThrows(IOException.class, () -> repo.save(closed,
                    closed.changeStatus(status, TODAY, tomorrow), null, tomorrow));
        assertEquals(closed, repo.task(task.id()));
        assertEquals(List.of(), board().searchBacklog("Просроченная", Set.of("Дача"), false));
    }

    @Test public void allClosedStatusesLeaveBacklogAndAnUnexpiredTaskCanBeReopened() throws Exception {
        for (Task.Status status : List.of(Task.Status.DONE, Task.Status.CANCELLED, Task.Status.DUPLICATE)) {
            Task task = create("Проверка " + status, "Дача", TODAY, null);
            repo.status(task.id(), status, TODAY, NOW);
            reopen();
            assertEquals(List.of(), board().searchBacklog("Проверка", Set.of("Дача"), false));
            assertFalse(vault.read(Paths.BACKLOG).contains(task.id().toString()));
            assertTrue(cardIds(closed(TODAY)).contains(task.id()));
        }
        Task task = create("До конца дня", "Дача", TODAY, null);
        repo.status(task.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(task.id(), Task.Status.OPEN, null, NOW.plusMinutes(1));
        assertEquals(List.of(task.id()), ids(board().searchBacklog("До конца", Set.of("Дача"), false)));
    }

    @Test public void expiresAfterDeadlineAndProducesOnlyOneOpenTaskPerTrigger() throws Exception {
        var meter = new Trigger(UUID.randomUUID(), "Календарная задача", Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.MONTHS, 1, TODAY.withDayOfMonth(15), 4);
        repo.saveTrigger(meter, NOW);
        reopen();
        assertEquals(List.of(meter), board().triggers);
        assertEquals(1, byTrigger(meter.id()).size());
        assertEquals(1, board().planned(TODAY.withDayOfMonth(15)).size());
        var dec15 = NOW.withDayOfMonth(15);
        repo.refresh(dec15);
        Task first = byTrigger(meter.id()).get(0);
        assertEquals(TODAY.withDayOfMonth(19), first.due());
        repo.refresh(dec15.plusDays(4));
        assertEquals(first.id(), byTrigger(meter.id()).get(0).id());
        var changes = repo.refresh(dec15.plusDays(5));
        assertEquals(1, changes.cancelled());
        assertEquals(Task.Status.CANCELLED, repo.task(first.id()).status());
        Task next = byTrigger(meter.id()).get(0);
        assertNotEquals(first.id(), next.id());
        assertEquals(List.of(next.id()), ids(board().planned(dec15.plusMonths(1).toLocalDate())));
        assertThrows(IOException.class, () -> repo.status(first.id(), Task.Status.OPEN, null, NOW));
        repo.refresh(dec15.plusMonths(1));
        assertEquals(List.of(next.id()), byTrigger(meter.id()).stream().map(Task::id).toList());
    }

    @Test public void calendarWeeksKeepTheirWeekdayAcrossMonthsAndSurviveReload() throws Exception {
        LocalDate start = LocalDate.of(2026, 12, 25);
        var trigger = new Trigger(UUID.randomUUID(), "Раз в две недели", Task.ANYWHERE, Trigger.Mode.CALENDAR,
                Trigger.Unit.WEEKS, 2, start, null);
        repo.saveTrigger(trigger, NOW);
        reopen();
        Trigger stored = board().triggers.get(0);
        assertEquals(trigger, stored);
        assertEquals(start, stored.nextSlot(LocalDate.of(2027, 1, 7), null, id -> false));
        assertEquals(LocalDate.of(2027, 1, 8), stored.nextSlot(LocalDate.of(2027, 1, 8), null, id -> false));
    }

    @Test public void earlyCalendarCompletionKeepsEndOfMonthSchedule() throws Exception {
        var firstDate = LocalDate.of(2027, 1, 31);
        var trigger = new Trigger(UUID.randomUUID(), "Последний день месяца", Task.ANYWHERE,
                Trigger.Mode.CALENDAR, Trigger.Unit.MONTHS, 1, firstDate, null);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(first.id()), ids(board().planned(firstDate)));
        repo.status(first.id(), Task.Status.DONE, TODAY, NOW);
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(next.id()), ids(board().planned(LocalDate.of(2027, 2, 28))));
        repo.status(next.id(), Task.Status.DONE, TODAY, NOW);
        var last = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(last.id()), ids(board().planned(LocalDate.of(2027, 3, 31))));
    }

    @Test public void weeksAfterDoneCountFromCompletionDate() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Неделя после выполнения", Task.ANYWHERE,
                Trigger.Mode.AFTER_DONE, Trigger.Unit.WEEKS, 1, TODAY, null);
        LocalDate completed = TODAY.plusDays(2);
        assertEquals(completed.plusWeeks(1), trigger.nextSlot(completed, completed, id -> false));
    }

    @Test public void afterDoneUsesActualCompletionAndCalendarClampsShortMonths() throws Exception {
        var setup = new Trigger(UUID.randomUUID(), "Интервал", "Любое", Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, null);
        assertEquals(TODAY, setup.nextSlot(TODAY, null, id -> false));
        Task done = Task.create(UUID.randomUUID(), "Интервал", "Любое", NOW, null, setup.id())
                .changeStatus(Task.Status.DONE, TODAY.plusDays(2), NOW.plusDays(2));
        assertEquals(TODAY.plusDays(9), setup.nextSlot(TODAY.plusDays(8), done.closedOn(), id -> false));
        var annual = new Trigger(UUID.randomUUID(), "Год", "Любое", Trigger.Mode.CALENDAR,
                Trigger.Unit.YEARS, 1, LocalDate.parse("2024-02-29"), null);
        assertEquals(LocalDate.parse("2025-02-28"), annual.nextSlot(LocalDate.parse("2025-02-28"), null, id -> false));
    }

    @Test public void failedBatchRecoversTruncatedWriteWithoutDuplicateEntries() throws Exception {
        Task task = create("Проверить");
        vault.failing = Paths.results(TODAY);
        assertThrows(IOException.class, () -> repo.status(task.id(), Task.Status.DONE, TODAY, NOW));
        assertNotNull(vault.payload);
        vault.failing = null;
        reopen();
        assertNull(vault.payload);
        assertEquals(List.of(task.id()), cardIds(closed(TODAY)));
        assertEquals(2, repo.task(task.id()).comments().size());
        reopen();
        assertEquals(List.of(task.id()), cardIds(closed(TODAY)));
    }

    @Test public void journalRecoversInitializationAndBlocksExternalConflict() throws Exception {
        vault = new MemoryVault();
        vault.failing = Paths.SCHEMA;
        assertThrows(IOException.class, this::reopen);
        vault.failing = null;
        reopen();
        Task task = create("Старая");
        vault.failing = Paths.results(TODAY);
        assertThrows(IOException.class, () -> repo.status(task.id(), Task.Status.DONE, TODAY, NOW));
        vault.failing = null;
        vault.write(Paths.results(TODAY), "Внешнее изменение");
        assertThrows(IOException.class, this::reopen);
        assertEquals("Внешнее изменение", vault.read(Paths.results(TODAY)));
    }

    @Test public void reorderWritesOnlyIndexAndRemovedLocationFallsBackToAnywhere() throws Exception {
        Task first = create("Первый", "Дача", null, null);
        var trigger = new Trigger(UUID.randomUUID(), "Тест местоположения", "Дача", Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null, 3, "", "");
        repo.saveTrigger(trigger, NOW);
        create("Второй");
        vault.written.clear();
        repo.move(first.id(), null, null);
        assertEquals(List.of(Paths.BACKLOG), vault.written);
        repo.locations(List.of("Любое", "Работа"));
        reopen();
        assertEquals("Любое", repo.task(first.id()).location());
        assertEquals(Task.ANYWHERE, board().triggers.get(0).location());
        assertEquals(Integer.valueOf(3), board().triggers.get(0).afterDays());
    }

    private void reopen() throws Exception {
        repo = new TrackRepository(vault, vault);
        repo.open();
    }

    private List<Board.Card> closed(LocalDate date) throws IOException {
        repo.openDay(date, TODAY);
        return board().closed(date);
    }

    private static List<UUID> cardIds(List<Board.Card> cards) {
        return cards.stream().map(Board.Card::id).toList();
    }

    private CalendarCounts.DayCounts calendarCounts(LocalDate date, LocalDate today) throws IOException {
        return new CalendarCounts(vault).read(date, today);
    }

    private Board board() { return repo.board(TODAY); }

    private Task create(String title) throws Exception { return create(title, "Любое", null, null); }

    private Task create(String title, String place, LocalDate due, LocalDate after) throws Exception {
        Task base = Task.create(UUID.randomUUID(), title, place, NOW, due, null);
        Task task = base.edit(title, "", "", due, after, place, List.of(), Map.of());
        repo.save(null, task, null, NOW);
        return repo.task(task.id());
    }

    private List<Task> byTrigger(UUID id) throws IOException {
        var result = new java.util.ArrayList<Task>();
        for (var entry : BacklogIndex.read(vault.read(Paths.BACKLOG)).values())
            if (id.equals(entry.trigger())) result.add(repo.task(entry.id()));
        return result;
    }

    private static List<UUID> ids(List<Board.Card> tasks) { return tasks.stream().map(Board.Card::id).toList(); }
}
