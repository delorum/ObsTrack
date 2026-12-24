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

    @Test public void searchClosedCombinesTitleAndLocationUsingOnlyTheIndex() throws Exception {
        var older = create("Отчёт за неделю", "Работа", null);
        var cancelled = create("Отчёт за день", "Работа", null);
        var elsewhere = create("Отчёт дома", "Квартира", null);
        create("Отчёт в бэклоге", "Работа", null);
        var hidden = create("Отчёт вне поиска", "Работа", null);
        var excluded = hidden.edit(hidden.title(), hidden.details(), hidden.motivation(), hidden.due(),
                false, hidden.location(), hidden.comments(), hidden.links());
        repo.save(hidden, excluded, null, NOW);
        repo.status(older.id(), Task.Status.DONE, TODAY.minusDays(1), NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        repo.status(elsewhere.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(hidden.id(), Task.Status.DONE, TODAY, NOW);

        reopen();
        vault.readFiles.clear();
        var board = board();
        assertEquals(List.of(cancelled.id(), older.id()), ids(board.searchClosed("ОТЧЕТ", Set.of("Работа"))));
        assertEquals(List.of(older.id()), ids(board.searchClosed("отчёт за неделю", Set.of("Работа"))));
        assertEquals(List.of(elsewhere.id()), ids(board.searchClosed("", Set.of("Квартира"))));
        assertEquals(Set.of(older.id(), cancelled.id(), elsewhere.id()),
                Set.copyOf(ids(board.searchClosed("", Set.of()))));
        assertTrue(board.searchClosed("вне поиска", Set.of()).isEmpty());
        assertTrue(vault.readFiles.isEmpty());
    }

    @Test public void searchIndicatorUsesBacklogMetadataAndAcceptsOlderIndexes() throws Exception {
        var indexed = create("Добавить в поиск");
        var hidden = create("Пропустить");
        var updated = hidden.edit(hidden.title(), hidden.details(), hidden.motivation(), hidden.due(),
                false, hidden.location(), hidden.comments(), hidden.links());
        repo.save(hidden, updated, TODAY, NOW);

        reopen();
        assertNull(board().card(indexed.id()).task());
        assertTrue(board().card(indexed.id()).indexOnClose());
        assertFalse(board().planned(TODAY).get(0).indexOnClose());

        vault.write(Paths.BACKLOG, vault.read(Paths.BACKLOG)
                .replace(",\"index_on_close\":true", "").replace(",\"index_on_close\":false", ""));
        reopen();
        assertFalse(board().card(indexed.id()).indexOnClose());
        assertTrue(repo.task(indexed.id()).indexOnClose());
        assertTrue(board().card(indexed.id()).indexOnClose());
        assertFalse(repo.task(hidden.id()).indexOnClose());

        repo.synchronize(TODAY);
        reopen();
        assertTrue(board().card(indexed.id()).indexOnClose());
        assertFalse(board().card(hidden.id()).indexOnClose());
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
                true, closed.location(), closed.comments(), closed.links())
                .changeStatus(Task.Status.CANCELLED, TODAY.minusDays(1), NOW);
        repo.save(closed, edited, null, NOW);
        entry = ClosedIndex.read(vault.read(Paths.CLOSED)).get(item.id());
        assertEquals("Новое имя", entry.title());
        assertEquals(TODAY.minusDays(1), entry.date());
        assertEquals(Task.Status.CANCELLED, entry.status());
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
        assertTrue(vault.readFiles.containsAll(List.of(Paths.BACKLOG, Paths.CLOSED)));
        assertFalse(vault.readFiles.contains(Paths.PLANS));
        assertFalse(vault.entries.containsKey(Paths.PLANS));
        assertEquals(List.of(TODAY), board().upcoming(active.id()));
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
        var solved = create("Сделано [точно] | проверка", "Дача", due);
        var cancelled = create("Отменено в этот день", "Работа", null);
        repo.status(solved.id(), Task.Status.DONE, yesterday, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, yesterday, NOW);
        var index = ClosedIndex.read(vault.read(Paths.CLOSED));
        var stale = index.get(cancelled.id());
        index.put(cancelled.id(), new ClosedIndex.Entry(cancelled.id(), "Устаревший заголовок", Task.Status.DONE,
                TODAY, null, due, Task.NO_LOCATION, stale.changed()));
        index.remove(solved.id());
        vault.write(Paths.CLOSED, ClosedIndex.write(index));
        vault.delete(Paths.task(solved));
        vault.delete(Paths.task(cancelled));

        reopen();
        vault.readFiles.clear();
        vault.listedDirectories.clear();
        vault.written.clear();
        assertEquals(List.of(
                new Board.Card(cancelled.id(), cancelled.title(), Task.Status.CANCELLED, null, "Работа", false, null),
                new Board.Card(solved.id(), solved.title(), Task.Status.DONE, due, "Дача", false, null)), closed(yesterday));
        assertEquals(List.of(Paths.results(yesterday)), vault.readFiles);
        assertTrue(vault.listedDirectories.isEmpty());
        assertTrue(vault.written.isEmpty());
    }

    @Test public void openingLegacyResultsAddsCardFieldsFromTheirTaskNotes() throws Exception {
        var yesterday = TODAY.minusDays(1);
        var due = TODAY.plusDays(2);
        var solved = create("Старая строка со статусом", "Дача", due);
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
        assertNull(vault.read(Paths.PLANS));
        assertEquals(TODAY, BacklogIndex.read(vault.read(Paths.BACKLOG)).get(first.id()).planned());
        repo.openDay(TODAY, TODAY);
        assertEquals(List.of(first.id(), second.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(archived.id()), cardIds(closed(yesterday)));
        vault.written.clear();
        repo.synchronize(TODAY);
        assertTrue(vault.written.isEmpty());
    }

    @Test public void syncingLegacyBacklogPreservesOrderAndStoresFilterFields() throws Exception {
        Task after = create("После даты", "Дача", TODAY.plusDays(7));
        Task urgent = create("Срочная [задача] | тест", "Дача", TODAY.plusDays(2));
        vault.write(Paths.BACKLOG, "# Бэклог\n\n- " + Markdown.wiki(after.id(), after.title())
                + "\n- " + Markdown.wiki(urgent.id(), urgent.title()) + "\n");
        assertThrows(IOException.class, this::reopen);
        repo.synchronize(TODAY);
        assertEquals(List.of(after.id(), urgent.id()), List.copyOf(BacklogIndex.read(vault.read(Paths.BACKLOG)).keySet()));

        vault.readFiles.clear();
        reopen();
        assertEquals(List.of(after.id(), urgent.id()), ids(board().searchBacklog("", Set.of("Дача"), false)));
        assertTrue(board().urgent(board().card(urgent.id())));
        assertFalse(vault.readFiles.contains(Paths.task(after)));
        assertFalse(vault.readFiles.contains(Paths.task(urgent)));

        Task original = repo.task(urgent.id());
        Task edited = original.edit(original.title(), original.details(), original.motivation(), TODAY.plusDays(14),
                true, "Работа", original.comments(), original.links());
        repo.save(original, edited, null, NOW);
        reopen();
        assertFalse(board().urgent(board().card(urgent.id())));
        assertEquals(List.of(urgent.id()), ids(board().searchBacklog("", Set.of("Работа"), false)));
    }

    @Test public void refreshDoesNotCancelTaskWhoseDeadlineChangedExternally() throws Exception {
        Task expired = create("Срок переносится", Task.NO_LOCATION, TODAY.minusDays(1));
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
        Task one = create("Истёк первый", Task.NO_LOCATION, TODAY.minusDays(1));
        Task two = create("Истёк второй", Task.NO_LOCATION, TODAY.minusDays(1));
        Task keep = create("Ещё есть время", Task.NO_LOCATION, TODAY);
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
        updated = repo.task(active.id());
        Task renamed = updated.edit("Новое имя", updated.details(), updated.motivation(), null, true,
                updated.location(), updated.comments(), updated.links());
        repo.save(updated, renamed, null, NOW);
        assertTrue(vault.read(Paths.task(linked)).contains("|Новое имя]]"));
    }

    @Test public void closingImmediatelyCreatesNextTaskAndPlanFromRecordedCompletionDate() throws Exception {
        LocalDate firstDate = TODAY.withDayOfMonth(6);
        LocalDate nextDate = TODAY.withDayOfMonth(31);
        var trigger = new Trigger(UUID.randomUUID(), "Постричься", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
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
        assertEquals(firstDate, repo.triggerHistory(trigger.id()).get(1).closedOn());
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(closedLater, next.created());
        assertEquals(List.of(next.id()), ids(board().planned(nextDate)));
        assertTrue(vault.read(Paths.plan(nextDate)).contains(Markdown.wiki(next.id(), next.title())));
        assertTrue(next.comments().stream().anyMatch(comment -> comment.text().contains(nextDate.toString())));

        vault.readFiles.clear();
        reopen();
        assertEquals(List.of(nextDate), repo.board(closedLater.toLocalDate()).upcoming(next.id()));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(closedLater));
        assertFalse(vault.readFiles.contains(Paths.triggerHistory(trigger.id())));
        assertEquals(List.of(next.id()), byTrigger(trigger.id()).stream().map(Task::id).toList());
        assertThrows(IOException.class, () -> repo.status(first.id(), Task.Status.OPEN, null, closedLater));
    }

    @Test public void earlyCompletionAndCancellationContinueFromTheirCorrespondingDates() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Досрочный повтор", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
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
        var other = new Trigger(UUID.randomUUID(), trigger.title(), Task.NO_LOCATION, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        var oneOff = create(trigger.title());
        repo.saveTrigger(trigger, NOW.minusDays(1));
        repo.saveTrigger(other, NOW.minusDays(1));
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
            var task = Task.create(UUID.randomUUID(), "Старый повтор", Task.NO_LOCATION, time, null, trigger);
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
        assertFalse(vault.entries.containsKey(LEGACY_ARCHIVE));
        assertNull(vault.read(oldArchivePath));
    }

    @Test public void expiredRepeatUsesCancellationDateForTheNextPlan() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Срок повторения", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, 0);
        repo.saveTrigger(trigger, NOW);
        var cancelled = NOW.plusDays(8);
        assertEquals(new TrackRepository.Refresh(1, 1), repo.refresh(cancelled));
        assertEquals(Task.Status.CANCELLED, repo.task(trigger.occurrence(TODAY)).status());
        var next = byTrigger(trigger.id()).get(0);
        assertEquals(TODAY.plusDays(15), next.due());
        assertEquals(List.of(next.id()), ids(board().planned(TODAY.plusDays(15))));
    }

    @Test public void firstOccurrenceCanLandOnTodayInBothModes() throws Exception {
        for (var mode : Trigger.Mode.values()) {
            var trigger = new Trigger(UUID.randomUUID(), "Сегодня " + mode, Task.NO_LOCATION, mode,
                    Trigger.Unit.DAYS, 7, TODAY.minusDays(21), 0);
            repo.saveTrigger(trigger, NOW);
            var first = repo.task(trigger.occurrence(TODAY));
            assertEquals(TODAY, first.due());
            assertEquals(List.of(TODAY), board().upcoming(first.id()));
            repo.status(first.id(), Task.Status.DONE, TODAY, NOW);
            assertEquals(List.of(TODAY.plusDays(7)), board().upcoming(trigger.occurrence(TODAY.plusDays(7))));
        }
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
    }

    @Test public void delayedClosureCanScheduleNextOccurrenceForToday() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Еженедельно", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.WEEKS, 1, TODAY.minusWeeks(2), null);
        repo.saveTrigger(trigger, NOW.minusWeeks(2));
        repo.status(trigger.occurrence(trigger.start()), Task.Status.DONE, TODAY.minusWeeks(1), NOW);
        assertEquals(List.of(trigger.occurrence(TODAY)), ids(board().planned(TODAY)));
    }

    @Test public void firstOccurrenceSkipsPastDatesBetweenPeriodsInBothModes() throws Exception {
        String oldState = Paths.ROOT + "/Состояние триггеров.md";
        vault.write(oldState, "Произвольное содержимое старого файла");
        for (var mode : Trigger.Mode.values()) {
            var trigger = new Trigger(UUID.randomUUID(), "Будущий повтор " + mode, Task.NO_LOCATION, mode,
                    Trigger.Unit.DAYS, 7, TODAY.minusDays(31), 0);
            repo.saveTrigger(trigger, NOW);
            var expected = TODAY.plusDays(4);
            var task = byTrigger(trigger.id()).get(0);
            assertEquals(trigger.occurrence(expected), task.id());
            assertEquals(expected, task.due());
            assertEquals(List.of(expected), board().upcoming(task.id()));
            assertEquals(List.of(TriggerHistory.Entry.from(task)), repo.triggerHistory(trigger.id()));
        }
        assertFalse(vault.readFiles.contains(oldState));
        assertNull(vault.read(Paths.plan(TODAY)));
    }

    @Test public void historyKeepsTenCreatedTasksAndEditsOnlyRowsStillPresent() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Длинная история", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 1, TODAY, null);
        repo.saveTrigger(trigger, NOW);
        var created = new java.util.ArrayList<Task>();
        for (int i = 0; i < 12; i++) {
            var current = byTrigger(trigger.id()).get(0);
            created.add(current);
            var time = NOW.plusDays(i + 1);
            repo.status(current.id(), Task.Status.DONE, time.toLocalDate(), time);
        }
        var active = byTrigger(trigger.id()).get(0);
        var before = repo.triggerHistory(trigger.id());
        assertEquals(10, before.size());
        assertEquals(active.id(), before.get(0).id());
        assertEquals(Task.Status.OPEN, before.get(0).status());
        assertFalse(before.stream().anyMatch(entry -> entry.id().equals(created.get(0).id())));
        var kept = before.get(1);
        var moved = TODAY.minusDays(4);
        repo.status(kept.id(), Task.Status.CANCELLED, moved, NOW.plusDays(14));
        repo.status(created.get(0).id(), Task.Status.CANCELLED, TODAY.plusDays(14), NOW.plusDays(14));
        reopen();
        var after = repo.triggerHistory(trigger.id());
        assertEquals(before.stream().map(TriggerHistory.Entry::id).toList(),
                after.stream().map(TriggerHistory.Entry::id).toList());
        assertEquals(moved, after.get(1).closedOn());
        assertEquals(Task.Status.CANCELLED, after.get(1).status());
        assertEquals(5, ClosedIndex.read(vault.read(Paths.CLOSED)).size());
        repo.synchronize(TODAY.plusDays(14));
        assertEquals(after, repo.triggerHistory(trigger.id()));

        var old = repo.task(created.get(0).id());
        var hidden = old.edit(old.title(), old.details(), old.motivation(), old.due(),
                false, old.location(), old.comments(), old.links());
        repo.save(old, hidden, null, NOW.plusDays(14));
        hidden = repo.task(old.id());
        var visible = hidden.edit(hidden.title(), hidden.details(), hidden.motivation(), hidden.due(),
                true, hidden.location(), hidden.comments(), hidden.links());
        repo.save(hidden, visible, null, NOW.plusDays(14));
        var index = ClosedIndex.read(vault.read(Paths.CLOSED));
        assertEquals(5, index.size());
        assertTrue(index.containsKey(old.id()));
        assertEquals(after, repo.triggerHistory(trigger.id()));
    }

    @Test public void cancellationCreatesItsFutureOccurrenceInTheSameExpirationBatch() throws Exception {
        create("Другая просроченная", Task.NO_LOCATION, TODAY);
        var trigger = new Trigger(UUID.randomUUID(), "Отмена в пакете", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, 0);
        repo.saveTrigger(trigger, NOW);
        var first = byTrigger(trigger.id()).get(0);
        var now = NOW.plusDays(8);
        assertEquals(new TrackRepository.Refresh(1, 1), repo.refresh(now, 1));
        assertEquals(Task.Status.CANCELLED, repo.triggerHistory(trigger.id()).get(1).status());
        assertEquals(first.id(), repo.triggerHistory(trigger.id()).get(1).id());

        reopen();
        assertEquals(new TrackRepository.Refresh(1, 0), repo.refresh(now, 1));
        var date = now.toLocalDate().plusDays(7);
        assertEquals(List.of(trigger.occurrence(date)), ids(board().planned(date)));
    }

    @Test public void nonemptyHistoryIsNotARequestToCreateAFirstOccurrence() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Есть история", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY, null);
        var task = Task.create(UUID.randomUUID(), trigger.title(), Task.NO_LOCATION, NOW, null, trigger.id())
                .changeStatus(Task.Status.DONE, TODAY, NOW);
        vault.write(Paths.trigger(trigger.id()), Markdown.trigger(trigger));
        vault.write(Paths.triggerHistory(trigger.id()), TriggerHistory.write(List.of(TriggerHistory.Entry.from(task))));
        reopen();
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
        assertTrue(byTrigger(trigger.id()).isEmpty());
    }

    @Test public void calendarRepeatSkipsAnUnindexedOccurrenceAndIndexWritesRecover() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Проверка индекса", Task.NO_LOCATION, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        var firstId = trigger.occurrence(TODAY);
        for (int day = 0; day < 6; day++) {
            // Complete these early, so the calendar still starts at the oldest occurrence.
            var time = NOW.plusMinutes(day);
            var id = trigger.occurrence(TODAY.plusDays(day));
            var task = Task.create(id, trigger.title(), Task.NO_LOCATION, time, null, trigger.id());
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
        repo.locations(List.of());
        assertEquals(Task.NO_LOCATION, repo.task(firstId).location());
        repo.synchronize(TODAY.plusDays(6));
        var id = firstId;
        assertEquals(Task.NO_LOCATION, Markdown.task(id, vault.read(Paths.task(id))).location());
        assertFalse(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(id));
    }

    @Test public void refreshCreatesMissingLegacyTriggerInTheNextFutureSlot() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Пропущенный старт", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 7, TODAY.minusDays(3), 4);
        vault.write(Paths.trigger(trigger.id()), Markdown.trigger(trigger));
        reopen();
        assertEquals(new TrackRepository.Refresh(0, 1), repo.refresh(NOW));
        var task = byTrigger(trigger.id()).get(0);
        assertEquals(List.of(task.id()), ids(board().planned(TODAY.plusDays(4))));
        assertEquals(TODAY.plusDays(8), task.due());
        assertNull(vault.read(Paths.plan(trigger.start())));
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
    }

    @Test public void succeedingOccurrenceAndPlanRecoverTogetherAfterFailedWrite() throws Exception {
        var trigger = new Trigger(UUID.randomUUID(), "Проверка восстановления", Task.NO_LOCATION, Trigger.Mode.AFTER_DONE,
                Trigger.Unit.DAYS, 5, TODAY.plusDays(2), null);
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
        assertEquals(TODAY, repo.triggerHistory(trigger.id()).get(1).closedOn());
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
        repo.locations(List.of());
        assertEquals(trigger.details(), board().triggers.get(0).details());
        assertEquals(trigger.motivation(), board().triggers.get(0).motivation());

        repo.refresh(NOW);
        Task first = byTrigger(id).get(0);
        assertEquals(trigger.details(), first.details());
        assertEquals(trigger.motivation(), first.motivation());

        repo.saveTrigger(new Trigger(id, trigger.title(), Task.NO_LOCATION, trigger.mode(), trigger.unit(),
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

    @Test public void oldAfterFieldsAreIgnoredInTaskBacklogAndTrigger() throws Exception {
        var item = create("Старая отложенная");
        String path = Paths.task(item);
        vault.write(path, vault.read(path).replace("title:", "after: \"2099-12-31\"\ntitle:"));
        vault.write(Paths.BACKLOG, vault.read(Paths.BACKLOG).replace("\"title\":", "\"after\":\"2099-12-31\",\"title\":"));
        var trigger = new Trigger(UUID.randomUUID(), "Старые настройки", Task.NO_LOCATION, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        String triggerPath = Paths.trigger(trigger.id());
        vault.write(triggerPath, Markdown.trigger(trigger).replace("title:", "after_days: \"90\"\ntitle:"));
        reopen();
        assertEquals(List.of(item.id()), ids(board().searchBacklog("", Set.of(), false)));
        assertEquals(item, repo.task(item.id()));
        repo.saveTrigger(trigger, NOW);
        assertFalse(vault.read(triggerPath).contains("after_days"));
    }

    @Test public void optingOutOfSearchKeepsDayResultsAndReciprocalDependencies() throws Exception {
        var source = create("Источник");
        var target = create("Зависимость");
        var linked = source.relate(Task.Relation.DEPENDS_ON, target.id(), true);
        repo.save(source, linked, null, NOW);
        assertEquals(List.of(source.id()), repo.task(target.id()).linked(Task.Relation.BLOCKS));

        var hidden = target.edit(target.title(), target.details(), target.motivation(), target.due(),
                false, target.location(), target.comments(), repo.task(target.id()).links());
        repo.save(repo.task(target.id()), hidden.changeStatus(Task.Status.DONE, TODAY, NOW), null, NOW);
        reopen();
        repo.taskForEditor(source.id());
        assertEquals(target.id(), board().card(target.id()).id());
        assertTrue(board().searchLinks(target.title(), source.id(), Set.of()).isEmpty());
        assertEquals(List.of(target.id()), ids(closed(TODAY)));
        repo.synchronize(TODAY);
        assertFalse(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(target.id()));

        var old = repo.task(target.id());
        var visible = old.edit(old.title(), old.details(), old.motivation(), old.due(),
                true, old.location(), old.comments(), old.links());
        repo.save(old, visible, null, NOW);
        assertEquals(List.of(target.id()), ids(board().searchLinks(target.title(), source.id(), Set.of())));
        assertEquals(List.of(target.id()), ids(closed(TODAY)));
    }

    @Test public void syncDropsClosedTaskEditedInObsidianWithAnUnquotedTitle() throws Exception {
        Task task = create("Проверить несколько заметок");
        repo.status(task.id(), Task.Status.DONE, TODAY, NOW);
        assertTrue(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(task.id()));
        String path = Paths.task(task);
        String original = vault.read(path);
        String edited = original.replace("title: \"Проверить несколько заметок\"", "title: Проверить несколько заметок")
                .replace("created: \"" + NOW + "\"", "created: " + NOW)
                .replace("status_changed: \"" + NOW + "\"", "status_changed: " + NOW)
                .replace("index_on_close: true", "index_on_close: false");
        assertNotEquals(original, edited);
        vault.write(path, edited);

        repo.synchronize(TODAY);

        assertFalse(ClosedIndex.read(vault.read(Paths.CLOSED)).containsKey(task.id()));
        assertEquals(edited, vault.read(path));
        assertEquals(List.of(task.id()), ids(closed(TODAY)));
        assertEquals(task.title(), repo.task(task.id()).title());
        assertFalse(repo.task(task.id()).indexOnClose());
    }

    @Test public void legacyDuplicateIsReadAsCancelledInTaskAndIndexes() throws Exception {
        var task = create("Старый дубликат");
        repo.status(task.id(), Task.Status.CANCELLED, TODAY, NOW);
        for (String path : List.of(Paths.task(task), Paths.CLOSED, Paths.results(TODAY)))
            vault.write(path, vault.read(path).replace("CANCELLED", "DUPLICATE"));
        reopen();
        assertEquals(3, Task.Status.values().length);
        assertEquals(Task.Status.CANCELLED, repo.task(task.id()).status());
        assertEquals(Task.Status.CANCELLED, closed(TODAY).get(0).status());
        assertEquals(new CalendarCounts.DayCounts(0, 0, 1), calendarCounts(TODAY, TODAY));
    }

    @Test public void initialVaultStartsWithoutTriggersAndReportsForeignFiles() throws Exception {
        assertTrue(board().triggers.isEmpty());
        assertTrue(vault.children(Paths.TRIGGERS).isEmpty());
        assertEquals(new TrackRepository.Refresh(0, 0), repo.refresh(NOW));
        assertTrue(board().searchBacklog("", Set.of(), false).isEmpty());
        vault.write("Tracker/чужая заметка.md", "Содержимое");
        reopen();
        assertEquals(List.of("Tracker/чужая заметка.md"), repo.synchronize(TODAY));
        assertEquals("Содержимое", vault.read("Tracker/чужая заметка.md"));
    }

    @Test public void normalRefreshIgnoresConflictCopiesAndOnlyManualSyncDeletesThem() throws Exception {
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

        String outside = "Дневник/Хроника/заметка.sync-conflict.md";
        vault.write(outside, "Личная заметка");
        vault.write("Tracker-old/Планы.md", "Не трогать");
        String state = Paths.ROOT + "/Состояние триггеров.md";
        vault.write(state, "Старые данные");
        vault.write(Paths.PLANS, "Не используется");
        String orphan = Paths.triggerHistory(UUID.randomUUID());
        vault.write(orphan, "Старый индекс");
        String historyConflict = Paths.TRIGGER_HISTORY + "/sync-conflict-1.md";
        vault.write(historyConflict, "Копия");
        vault.write(Paths.DAYS + "/посторонний файл.md", "Посторонний файл");
        reopen();
        repo.refresh(NOW);
        for (String file : copies) assertNotNull(vault.read(file));
        vault.listedDirectories.clear();
        vault.written.clear();
        vault.readFiles.clear();
        assertEquals(List.of(Paths.DAYS + "/посторонний файл.md"), repo.synchronize(TODAY));
        assertEquals("Посторонний файл", vault.read(Paths.DAYS + "/посторонний файл.md"));
        assertTrue(vault.listedDirectories.stream().allMatch(path -> path.equals("Tracker") || path.startsWith("Tracker/")));
        assertTrue(vault.written.stream().allMatch(path -> path.startsWith("Tracker/")));
        assertTrue(vault.readFiles.stream().allMatch(path -> path.startsWith("Tracker/")));
        for (String file : copies) assertNull(vault.read(file));
        for (String file : List.of(state, Paths.PLANS, historyConflict, orphan)) assertNull(vault.read(file));
        assertEquals("Личная заметка", vault.read(outside));
        assertEquals("Не трогать", vault.read("Tracker-old/Планы.md"));
        assertEquals(original, repo.task(original.id()));
    }

    @Test public void foreignFilesSurviveIndexRepairAndAppearInTheReport() throws Exception {
        var task = create("В плане");
        repo.schedule(task.id(), TODAY, true, NOW);
        var notes = List.of(Paths.ROOT + "/фото.png", Paths.TASKS + "/заметка.md",
                Paths.parent(Paths.task(task)) + "/список.md", Paths.TRIGGERS + "/пояснения.md",
                Paths.TRIGGER_HISTORY + "/описание.md", Paths.ARCHIVE + "/моё.md",
                Paths.day(TODAY) + "/заметка.md", Paths.DAYS + "/другое/данные.txt",
                Paths.ROOT + "/папка/вложенная/файл.md");
        for (String path : notes) vault.write(path, "Моя заметка");
        String copy = Paths.ROOT + "/папка/вложенная/тест.sync-conflict.md";
        vault.write(copy, "Копия");
        vault.listedDirectories.clear();
        reopen();
        assertFalse(vault.listedDirectories.contains(Paths.ROOT + "/папка"));
        vault.write(Paths.BACKLOG, "Неполный индекс");
        vault.readFiles.clear();
        assertEquals(notes.stream().sorted().toList(), repo.synchronize(TODAY));
        assertTrue(notes.stream().noneMatch(vault.readFiles::contains));
        assertNull(vault.read(copy));
        for (String path : notes) assertEquals("Моя заметка", vault.read(path));
        assertEquals(List.of(TODAY), board().upcoming(task.id()));
        reopen();
        assertEquals(task.title(), repo.task(task.id()).title());
    }

    @Test public void brokenTaskOrTriggerStillStopsSyncBeforeCleanup() throws Exception {
        var task = create("Важная задача");
        String conflict = Paths.ROOT + "/файл.sync-conflict.md";
        vault.write(conflict, "Копия");
        for (String path : List.of(Paths.trigger(UUID.randomUUID()), Paths.task(task))) {
            vault.write(path, "Повреждено");
            vault.written.clear();
            assertTrue(assertThrows(IOException.class, () -> repo.synchronize(TODAY)).getMessage().contains(path));
            assertTrue(vault.written.isEmpty());
            assertEquals("Копия", vault.read(conflict));
            vault.delete(path);
        }
    }

    @Test public void changingNotesKeepsMarkdownBodyAndReciprocalLinks() throws Exception {
        Task parent = create("Корпус");
        Task child = create("Подзадача | [вики]");
        Task related = create("Другая задача");
        var comment = new Task.Comment(UUID.randomUUID(), NOW, "Комментарий\n<!-- obstrack:details -->", false);
        var linked = parent.edit(parent.title(), "    Markdown code\n\n## Заголовок\n",
                "Причина", null, true, parent.location(), List.of(comment),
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
                true, linked.location(), List.of(), Map.of(Task.Relation.CHILDREN, List.of(child.id())));
        repo.save(linked, renamed, null, NOW);
        assertTrue(vault.read(Paths.task(child)).contains("|Переименовано]]"));
        assertTrue(vault.read(Paths.plan(TODAY)).contains("|Корпус]]"));
        repo.openDay(TODAY, TODAY);
        assertTrue(vault.read(Paths.plan(TODAY)).contains("|Переименовано]]"));
        reopen();
        assertEquals(List.of(), repo.task(related.id()).linked(Task.Relation.RELATED));
        assertEquals(List.of(), repo.task(child.id()).linked(Task.Relation.DUPLICATED_BY));
        assertEquals(List.of("Связи «Дублирует» изменены\nБыло:\n• Подзадача | [вики]\nСтало:\n—",
                        "Связи «Связанные» изменены\nБыло:\n• Другая задача\nСтало:\n—",
                        "Заголовок изменён\nБыло:\nКорпус\nСтало:\nПереименовано"),
                repo.task(parent.id()).comments().stream().map(Task.Comment::text).toList());
    }

    @Test public void dailyOrderIsLazyAndReorderingOnlyWritesThatDay() throws Exception {
        var a = create("А");
        var b = create("Б");
        var c = create("В");
        repo.schedule(a.id(), TODAY, true, NOW);
        repo.schedule(b.id(), TODAY, true, NOW);
        var backlog = vault.read(Paths.BACKLOG);
        reopen();
        repo.openDay(TODAY, TODAY);
        assertEquals(List.of(a.id(), b.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(b.id(), a.id()), ids(board().searchBacklog("", Set.of(), true)));
        vault.written.clear();
        repo.move(b.id(), null, TODAY);
        assertEquals(List.of(Paths.plan(TODAY)), vault.written);
        assertEquals(backlog, vault.read(Paths.BACKLOG));
        repo.move(a.id(), null, TODAY);
        reopen();
        repo.schedule(c.id(), TODAY, true, NOW);
        assertEquals(List.of(a.id(), b.id(), c.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(c.id(), b.id(), a.id()), ids(board().searchBacklog("", Set.of(), true)));
        repo.status(b.id(), Task.Status.DONE, TODAY, NOW);
        assertEquals(List.of(a.id(), c.id()), Markdown.index(vault.read(Paths.plan(TODAY)), "План"));
        repo.status(b.id(), Task.Status.OPEN, null, NOW);
        assertEquals(List.of(a.id(), c.id(), b.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(TODAY), board().upcoming(b.id()));
        assertTrue(board().searchBacklog("", Set.of(), false).isEmpty());
    }

    @Test public void migrationRecoversAndNeverImportsObsoletePlansAgain() throws Exception {
        var task = create("Дело");
        var closed = create("Закрытая");
        repo.status(closed.id(), Task.Status.DONE, TODAY, NOW);
        var ids = List.of(task.id(), closed.id());
        vault.write(Paths.plan(TODAY), Markdown.index("План", ids, id -> "Дело"));
        vault.write(Paths.PLANS, legacyPlans(Map.of(TODAY, ids)));
        vault.write(Paths.SCHEMA, VaultData.LEGACY_FORMAT);
        vault.failing = Paths.SCHEMA;
        assertThrows(IOException.class, this::reopen);
        assertNotNull(vault.payload);
        vault.failing = null;
        reopen();
        assertNull(vault.payload);
        assertEquals(VaultData.FORMAT, vault.read(Paths.SCHEMA));
        assertEquals(TODAY, BacklogIndex.read(vault.read(Paths.BACKLOG)).get(task.id()).planned());
        assertEquals(List.of(task.id()), Markdown.index(vault.read(Paths.plan(TODAY)), "План"));
        assertNotNull(vault.read(Paths.PLANS));
        var target = TODAY.plusDays(2);
        repo.reschedule(task.id(), TODAY, target, NOW);
        vault.readFiles.clear();
        reopen();
        assertFalse(vault.readFiles.contains(Paths.PLANS));
        assertEquals(List.of(target), board().upcoming(task.id()));
        repo.synchronize(TODAY);
        assertNull(vault.read(Paths.PLANS));
        assertEquals(List.of(target), board().upcoming(task.id()));
    }

    @Test public void manualSyncDerivesDatesFromDayFilesAndKeepsTheirOrder() throws Exception {
        var a = create("А");
        var b = create("Б");
        repo.schedule(a.id(), TODAY, true, NOW);
        var tomorrow = TODAY.plusDays(1);
        vault.delete(Paths.plan(TODAY));
        vault.write(Paths.plan(tomorrow), Markdown.index("План", List.of(a.id(), b.id()), id -> "Дело"));
        repo.synchronize(TODAY);
        repo.openDay(tomorrow, TODAY);
        assertEquals(List.of(a.id(), b.id()), ids(board().planned(tomorrow)));
        assertEquals(List.of(b.id(), a.id()), ids(board().searchBacklog("", Set.of(), true)));
        assertEquals(List.of(tomorrow), board().upcoming(a.id()));
        repo.refresh(NOW.plusDays(2));
        reopen();
        assertNull(vault.read(Paths.plan(tomorrow)));
        assertFalse(vault.read(Paths.BACKLOG).contains("\"planned\""));
    }

    @Test public void dayPlansStaySeparateAndCustomCloseMovesOnlyResult() throws Exception {
        Task one = create("Первая");
        Task two = create("Вторая");
        var tomorrow = TODAY.plusDays(1);
        repo.schedule(one.id(), TODAY, true, NOW);
        repo.schedule(two.id(), TODAY, true, NOW);
        repo.move(two.id(), one.id(), TODAY);
        assertEquals(List.of(two.id(), one.id()), ids(board().planned(TODAY)));
        repo.schedule(one.id(), tomorrow, true, NOW);
        assertEquals(List.of(two.id()), ids(board().planned(TODAY)));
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
        assertEquals(List.of(TODAY), board().upcoming(one.id()));
        assertEquals(one.id(), BacklogIndex.read(vault.read(Paths.BACKLOG)).keySet().iterator().next());
        assertNull(vault.read(Paths.plan(tomorrow)));
        repo.synchronize(TODAY);
        assertEquals(List.of(TODAY), board().upcoming(one.id()));
    }

    @Test public void backlogCombinesPrefixFuzzyPlaceDateAndUrgency() throws Exception {
        Task fuzzy = create("Большой рюкзак");
        Task prefix = create("Рюкзак синий");
        Task urgent = create("Рюкзак новый", "Дача", TODAY.plusDays(7));
        Task eightDays = create("Рюкзак через восемь дней", "Дача", TODAY.plusDays(8));
        Task hidden = create("Рюкзак скрытый", "Дача", null);
        Task after = create("Рюкзак доступный", "Дача", null);
        assertEquals(List.of(urgent.id(), after.id(), hidden.id(), eightDays.id(), prefix.id(), fuzzy.id()),
                ids(board().searchBacklog("рюкзак", Set.of(), false)));
        assertEquals(List.of(urgent.id(), after.id(), hidden.id(), eightDays.id()), ids(board().searchBacklog("рюкзак", Set.of("Дача"), false)));
        assertFalse(board().urgent(board().card(eightDays.id())));
        assertTrue(ids(board().searchBacklog("", Set.of(), false)).contains(hidden.id()));
        repo.move(prefix.id(), null, null);
        assertEquals(prefix.id(), board().searchBacklog("", Set.of(), false).get(1).id());
    }

    @Test public void newTaskStartsOpenAndAddingItToTodayDoesNotCloseOrDuplicateIt() throws Exception {
        Task task = Task.create(UUID.randomUUID(), "Добавить на сегодня", "Любое", NOW, null, null);
        for (Task.Status status : List.of(Task.Status.DONE, Task.Status.CANCELLED)) {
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

    @Test public void eventDatePrefersPlanThenDeadlineThenToday() {
        var tomorrow = TODAY.plusDays(1);
        assertEquals(tomorrow, Board.eventDate(tomorrow, TODAY.plusDays(3), TODAY));
        assertEquals(tomorrow, Board.eventDate(null, tomorrow, TODAY));
        assertEquals(TODAY, Board.eventDate(null, null, TODAY));
        assertEquals(TODAY, Board.eventDate(null, TODAY.minusDays(1), TODAY));
        assertFalse(Board.isEvent(null, null));
        assertFalse(Board.isEvent(null, TODAY));
        assertTrue(Board.isEvent(tomorrow, tomorrow));
    }

    @Test public void reschedulingEventMovesDeadlineAndPlanTogether() throws Exception {
        Task task = create("Спектакль", Task.NO_LOCATION, TODAY);
        repo.schedule(task.id(), TODAY, true, NOW);
        var target = TODAY.plusDays(5);
        assertThrows(IOException.class, () -> repo.reschedule(task.id(), TODAY, TODAY.minusDays(1), NOW));
        repo.reschedule(task.id(), TODAY, target, NOW.plusMinutes(1));
        reopen();
        var moved = repo.task(task.id());
        assertEquals(target, moved.due());
        assertEquals(List.of(target), board().upcoming(task.id()));
        String change = "\nБыло:\n" + TODAY + "\nСтало:\n" + target;
        assertTrue(moved.comments().stream().anyMatch(c -> c.text().contains("Дата плана изменена" + change)));
        assertTrue(moved.comments().stream().anyMatch(c -> c.text().contains("Срок «Сделать до» изменён" + change)));
        repo.reschedule(task.id(), target, TODAY, NOW.plusMinutes(2));
        assertEquals(TODAY, repo.task(task.id()).due());
        assertEquals(List.of(TODAY), board().upcoming(task.id()));
    }

    @Test public void rescheduleReplacesThePlanAndHonorsDeadline() throws Exception {
        LocalDate target = TODAY.plusDays(2);
        Task task = create("Перенос", Task.NO_LOCATION, target);
        repo.schedule(task.id(), TODAY, true, NOW);

        assertThrows(IOException.class, () -> repo.reschedule(task.id(), TODAY, TODAY.minusDays(1), NOW));
        assertThrows(IOException.class, () -> repo.reschedule(task.id(), TODAY, target.plusDays(1), NOW));
        assertEquals(List.of(task.id()), ids(board().planned(TODAY)));

        repo.reschedule(task.id(), TODAY, target, NOW.plusMinutes(1));
        reopen();
        assertNull(vault.read(Paths.plan(TODAY)));
        assertEquals(List.of(target), board().upcoming(task.id()));
        assertEquals("Дата плана изменена\nБыло:\n" + TODAY + "\nСтало:\n" + target,
                repo.task(task.id()).comments().get(0).text());
    }

    @Test public void editorMovesOrClearsTheOnlyPlan() throws Exception {
        Task task = create("Запланированная");
        LocalDate tomorrow = TODAY.plusDays(1);
        LocalDate later = TODAY.plusDays(2);
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(task.id(), tomorrow, true, NOW);
        assertEquals(tomorrow, board().preferredPlan(task.id(), tomorrow, TODAY));
        assertEquals(tomorrow, board().preferredPlan(task.id(), null, TODAY));
        assertEquals(tomorrow, board().preferredPlan(task.id(), TODAY, tomorrow));
        vault.written.clear();
        Task current = repo.task(task.id());
        repo.save(current, current, tomorrow, tomorrow, NOW);
        assertTrue(vault.written.isEmpty());

        repo.save(current, current, tomorrow, later, NOW);
        reopen();
        assertEquals(List.of(later), board().upcoming(task.id()));
        assertTrue(board().planned(tomorrow).isEmpty());

        current = repo.task(task.id());
        repo.save(current, current, later, null, NOW);
        reopen();
        assertTrue(board().upcoming(task.id()).isEmpty());
    }

    @Test public void scheduledArrowMovesBetweenDaysAndSameDateKeepsOrder() throws Exception {
        var task = create("Перенести");
        var other = create("Оставить");
        var tomorrow = TODAY.plusDays(1);
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(other.id(), TODAY, true, NOW);
        var selected = board().searchBacklog("Перенести", Set.of(), true).get(0);
        var from = board().preferredPlan(selected.id(), null, TODAY);
        repo.reschedule(selected.id(), from, tomorrow, NOW.plusMinutes(1));
        reopen();
        assertEquals(List.of(other.id()), ids(board().planned(TODAY)));
        assertEquals(List.of(tomorrow), board().upcoming(task.id()));
        assertEquals(new CalendarCounts.DayCounts(1, 0, 0), calendarCounts(TODAY, TODAY));
        repo.schedule(task.id(), TODAY, true, NOW.plusMinutes(2));
        reopen();
        assertNull(vault.read(Paths.plan(tomorrow)));
        assertEquals(List.of(other.id(), task.id()), ids(board().planned(TODAY)));
        vault.written.clear();
        repo.schedule(other.id(), TODAY, true, NOW.plusMinutes(3));
        assertTrue(vault.written.isEmpty());
        assertEquals(List.of(other.id(), task.id()), ids(board().planned(TODAY)));
    }

    @Test public void migrationAndSyncRepairLegacyDuplicatesUsingLastPlanOrNearestDate() throws Exception {
        var later = TODAY.plusDays(3);
        var task = create("Изменили дату");
        var fallback = create("Нет истории");
        repo.schedule(task.id(), TODAY, true, NOW);
        repo.schedule(task.id(), later, true, NOW.plusMinutes(1));
        String duplicate = Markdown.index(VaultData.PLAN_HEADING, List.of(task.id(), fallback.id()), id -> "Дело");
        var plans = new java.util.TreeMap<LocalDate, List<UUID>>();
        plans.put(TODAY, List.of(task.id(), fallback.id()));
        plans.put(later, List.of(task.id(), fallback.id()));
        for (boolean sync : List.of(false, true)) {
            vault.write(Paths.plan(TODAY), duplicate);
            vault.write(Paths.plan(later), duplicate);
            vault.write(Paths.PLANS, legacyPlans(plans));
            if (sync) repo.synchronize(TODAY);
            else {
                vault.write(Paths.SCHEMA, VaultData.LEGACY_FORMAT);
                vault.write(Paths.BACKLOG, vault.read(Paths.BACKLOG).replace(",\"planned\":\"" + later + "\"", ""));
                reopen();
                repo.refresh(NOW);
            }
            reopen();
            assertEquals(List.of(later), board().upcoming(task.id()));
            assertEquals(List.of(TODAY), board().upcoming(fallback.id()));
            assertEquals(List.of(fallback.id()), Markdown.index(vault.read(Paths.plan(TODAY)), VaultData.PLAN_HEADING));
            assertEquals(List.of(task.id()), Markdown.index(vault.read(Paths.plan(later)), VaultData.PLAN_HEADING));
            vault.written.clear();
            repo.refresh(NOW);
            assertTrue(vault.written.isEmpty());
        }
    }

    @Test public void schedulingCannotPassDeadlineButAllowsDeadlineDay() throws Exception {
        LocalDate due = TODAY.plusDays(2);
        Task task = create("Задача со сроком", Task.NO_LOCATION, due);
        assertThrows(IOException.class, () -> repo.schedule(task.id(), due.plusDays(1), true, NOW));
        repo.schedule(task.id(), due, true, NOW);
        assertEquals(List.of(task.id()), ids(board().planned(due)));

        Task planned = repo.task(task.id());
        var changed = planned.edit(planned.title(), planned.details(), planned.motivation(), TODAY, planned.indexOnClose(),
                planned.location(), planned.comments(), planned.links());
        assertThrows(IOException.class, () -> repo.save(planned, changed, due, due, NOW));
        assertEquals(due, repo.task(task.id()).due());

        Task expired = create("Просроченная", Task.NO_LOCATION, TODAY.minusDays(1));
        assertThrows(IOException.class, () -> repo.schedule(expired.id(), TODAY, true, NOW));
        assertTrue(board().planned(TODAY).isEmpty());
    }

    @Test public void plannedFilterIncludesTodayAndFutureButNotHistoricalPlans() throws Exception {
        Task morning = create("План утром", "Дача", null);
        Task future = create("План потом", "Дача", null);
        Task old = create("План вчера", "Дача", null);
        Task elsewhere = create("План дома");
        var yesterday = TODAY.minusDays(1);
        var tomorrow = TODAY.plusDays(1);
        repo.schedule(old.id(), yesterday, true, NOW.minusDays(1));
        repo.schedule(morning.id(), TODAY, true, NOW);
        repo.save(future, future, tomorrow, NOW);
        repo.schedule(elsewhere.id(), tomorrow, true, NOW);
        assertEquals(List.of(morning.id(), future.id()),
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
        repo.status(elsewhere.id(), Task.Status.CANCELLED, yesterday, NOW);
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
        repo.schedule(create("Второй план").id(), other, true, NOW.minusYears(1).minusDays(1));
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
        assertTrue(event.text().contains("Статус изменён\nБыло:\nНе сделано\nСтало:\nСделано"));
        assertTrue(event.text().contains("Дата закрытия изменена\nБыло:\n—\nСтало:\n" + yesterday));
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
        assertEquals(List.of("Дата плана изменена\nБыло:\n—\nСтало:\n" + TODAY, "Задача создана"),
                legacy.comments().stream().map(Task.Comment::text).toList());

        var latest = legacy.comment(NOW.plusMinutes(1), "Новый комментарий");
        repo.save(legacy, latest, null, NOW.plusMinutes(1));
        String saved = vault.read(path);
        assertTrue(saved.indexOf("Новый комментарий") < saved.indexOf("Дата плана изменена"));
        assertTrue(saved.indexOf("Дата плана изменена") < saved.indexOf("Задача создана"));
        reopen();
        assertEquals(latest.comments(), repo.task(active.id()).comments());
    }

    @Test public void recordsSettingsPlansAndBacklinksInHistory() throws Exception {
        var task = create("Первая задача");
        var other = create("Вторая задача");
        var due = TODAY.plusDays(2);
        var modified = task.edit(task.title(), task.details(), task.motivation(), due, false, "Дача",
                task.comments(), Map.of(Task.Relation.DEPENDS_ON, List.of(other.id())));
        var editedAt = NOW.plusMinutes(1);
        repo.save(task, modified, TODAY, editedAt);
        repo.schedule(task.id(), TODAY, false, NOW.plusMinutes(2));
        repo.schedule(task.id(), TODAY, false, NOW.plusMinutes(3));

        reopen();
        var history = repo.task(task.id()).comments().stream().map(Task.Comment::text).toList();
        assertEquals(List.of(
                "Дата плана изменена\nБыло:\n" + TODAY + "\nСтало:\n—",
                "Связи «Зависит от» изменены\nБыло:\n—\nСтало:\n• Вторая задача",
                "Добавление в поиск после закрытия\nБыло:\nДа\nСтало:\nНет",
                "Местоположение изменено\nБыло:\n—\nСтало:\nДача",
                "Срок «Сделать до» изменён\nБыло:\n—\nСтало:\n" + due,
                "Дата плана изменена\nБыло:\n—\nСтало:\n" + TODAY,
                "Задача создана"), history);
        var backlink = repo.task(other.id()).comments().get(0);
        assertEquals("Связи «Блокирует» изменены\nБыло:\n—\nСтало:\n• Первая задача", backlink.text());
        assertEquals(editedAt, backlink.date());

        repo.locations(List.of());
        assertEquals("Местоположение изменено\nБыло:\nДача\nСтало:\n—",
                repo.task(task.id()).comments().get(0).text());
    }

    @Test public void savesDatedHistoryAndRepairsAliasesOnlyForTheOpenedDay() throws Exception {
        LocalDate tomorrow = TODAY.plusDays(1);
        Task draft = Task.create(UUID.randomUUID(), "Первый заголовок", Task.NO_LOCATION, NOW, null, null);
        repo.save(null, draft, TODAY, NOW);
        repo.schedule(draft.id(), tomorrow, true, NOW.plusMinutes(1));
        repo.schedule(draft.id(), tomorrow, true, NOW.plusMinutes(2));
        var current = repo.task(draft.id());
        assertEquals(List.of("Дата плана изменена\nБыло:\n" + TODAY + "\nСтало:\n" + tomorrow, "Дата плана изменена\nБыло:\n—\nСтало:\n" + TODAY,
                        "Задача создана"),
                current.comments().stream().map(Task.Comment::text).toList());
        assertEquals(List.of(NOW.plusMinutes(1), NOW, NOW),
                current.comments().stream().map(Task.Comment::date).toList());

        var formerlyScheduled = vault.read(Paths.plan(tomorrow)).replace("\n", "\r\n");
        vault.write(Paths.plan(tomorrow), formerlyScheduled);
        reopen();
        var changes = current.edit("Заголовок $2", "Строка 1\nСтрока 2", "Причина", null, true,
                current.location(), current.comments(), current.links());
        vault.written.clear();
        repo.save(current, changes, null, NOW.plusMinutes(3));
        assertEquals(List.of(Paths.task(current), Paths.BACKLOG), vault.written);
        assertEquals(formerlyScheduled, vault.read(Paths.plan(tomorrow)));
        repo.openDay(tomorrow, TODAY);
        assertEquals(formerlyScheduled.replace("Первый заголовок", "Заголовок $2"),
                vault.read(Paths.plan(tomorrow)));
        assertNull(vault.read(Paths.plan(TODAY)));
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
                NOW.minusDays(1), saved.statusChanged(), saved.closedOn(), saved.due(), saved.indexOnClose(),
                saved.location(), saved.trigger(), saved.comments(), saved.links());
        assertThrows(IOException.class, () -> repo.save(saved, otherCreationDate, null, NOW));
    }

    @Test public void historicalDayShowsCompletedAndCancelledTasksRegardlessOfSearchSetting() throws Exception {
        Task planned = create("Не выполнена");
        Task solved = create("Выполнена");
        Task cancelled = create("Видимая отмена");
        Task hidden = create("Скрытая отмена");
        repo.schedule(planned.id(), TODAY, true, NOW);
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        var optedOut = hidden.edit(hidden.title(), hidden.details(), hidden.motivation(), hidden.due(),
                false, hidden.location(), hidden.comments(), hidden.links());
        repo.save(hidden, optedOut.changeStatus(Task.Status.CANCELLED, TODAY, NOW), null, NOW);
        Board snapshot = board();

        var current = snapshot.dayView(TODAY, TODAY);
        assertEquals(List.of(planned.id()), ids(current.planned()));
        assertEquals(List.of(hidden.id(), cancelled.id(), solved.id()), ids(current.finished()));

        var tomorrow = TODAY.plusDays(1);
        var past = snapshot.dayView(TODAY, tomorrow);
        assertTrue(past.past());
        assertTrue(past.planned().isEmpty());
        assertEquals(ids(current.finished()), ids(past.finished()));
        assertEquals(new CalendarCounts.DayCounts(0, 1, 2), calendarCounts(TODAY, tomorrow));

        repo.synchronize(tomorrow);
        repo.openDay(TODAY, tomorrow);
        var repaired = repo.board(tomorrow);
        assertEquals(ids(past.finished()), ids(repaired.dayView(TODAY, tomorrow).finished()));
        var found = repaired.searchLinks(cancelled.title(), planned.id(), Set.of());
        assertEquals(List.of(cancelled.id()), ids(found));
        assertEquals(Task.Status.CANCELLED, found.get(0).status());
        assertTrue(repaired.searchLinks(hidden.title(), planned.id(), Set.of()).isEmpty());
    }

    @Test public void scheduledOrderFollowsBacklogWithinEachDayAndColorsFollowEachPlanDate() throws Exception {
        var due = TODAY.plusDays(12);
        var task = create("Событие", Task.NO_LOCATION, due);
        var other = create("Другая");
        var first = due.minusDays(8);
        var event = create("Встреча", Task.NO_LOCATION, due);
        var urgent = create("Срочная", Task.NO_LOCATION, due);
        repo.schedule(event.id(), due, true, NOW);
        repo.schedule(task.id(), first, true, NOW);
        repo.schedule(other.id(), first, true, NOW);
        repo.schedule(urgent.id(), due.minusDays(7), true, NOW);
        reopen();
        assertEquals(List.of(other.id(), task.id(), urgent.id(), event.id()), ids(board().searchBacklog("", Set.of(), true)));
        assertEquals(new CalendarCounts.DayCounts(2, 0, 0), calendarCounts(first, TODAY));
        assertEquals(new CalendarCounts.DayCounts(0, 1, 0, 0, 0, false), calendarCounts(due.minusDays(7), TODAY));
        assertEquals(new CalendarCounts.DayCounts(0, 0, 1, 0, 0, false), calendarCounts(due, TODAY));
    }

    @Test public void calendarUsesPlanDateAndSeparatesDeadlineDay() throws Exception {
        var soon = create("Скоро", Task.NO_LOCATION, TODAY.plusDays(7));
        var later = create("Через восемь дней", Task.NO_LOCATION, TODAY.plusDays(8));
        var day = TODAY.plusDays(3);
        repo.schedule(soon.id(), day, true, NOW);
        repo.schedule(later.id(), day, true, NOW);
        assertTrue(board().urgent(board().card(soon.id())));
        assertFalse(board().urgent(board().card(later.id())));
        vault.readFiles.clear();
        var reader = new CalendarCounts(vault);
        assertEquals(new CalendarCounts.DayCounts(0, 2, 0, 0, 0, false), reader.read(day, TODAY));
        assertEquals(new CalendarCounts.DayCounts(0, 2, 0, 0, 0, false), reader.read(day, TODAY.plusDays(1)));
        assertEquals(List.of(Paths.plan(day), Paths.BACKLOG, Paths.plan(day)), vault.readFiles);
    }

    @Test public void calendarTodayIncludesOpenPlansAndBothClosedCounts() throws Exception {
        Task planned = create("В плане");
        Task urgent = create("Сегодня срок", Task.NO_LOCATION, TODAY);
        repo.schedule(urgent.id(), TODAY, true, NOW);
        Task solved = create("Сегодня решена");
        Task cancelled = create("Сегодня отменена");
        repo.schedule(planned.id(), TODAY, true, NOW);
        repo.schedule(solved.id(), TODAY, true, NOW);
        repo.status(solved.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(cancelled.id(), Task.Status.CANCELLED, TODAY, NOW);
        reopen();
        assertEquals(new CalendarCounts.DayCounts(1, 0, 1, 1, 1, false), calendarCounts(TODAY, TODAY));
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

        assertEquals(new CalendarCounts.DayCounts(0, 0, 0, 0, 0, true), calendarCounts(TODAY, TODAY));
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
        repo.status(item.id(), Task.Status.CANCELLED, TODAY, NOW.plusMinutes(1));
        assertEquals(new CalendarCounts.DayCounts(0, 0, 1), calendarCounts(TODAY, TODAY));

        Task stored = repo.task(item.id());
        var due = TODAY.plusDays(2);
        Task renamed = stored.edit("Новая подпись", stored.details(), stored.motivation(), due, stored.indexOnClose(),
                "Дача", stored.comments(), stored.links());
        repo.save(stored, renamed, null, NOW.plusMinutes(2));
        String oldResults = vault.read(Paths.results(TODAY));
        assertTrue(oldResults.contains("|Старая подпись]]"));

        repo.openDay(TODAY, TODAY);
        String newResults = vault.read(Paths.results(TODAY));
        assertTrue(newResults.contains("|Новая подпись]]"));
        var entry = ResultsIndex.read(newResults).get(item.id());
        assertEquals(Task.Status.CANCELLED, entry.status());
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

    @Test public void expiredTaskAllowsCorrectionsAndReopeningWithClearedDeadline() throws Exception {
        Task task = create("Просроченная", "Дача", TODAY);
        var tomorrow = NOW.plusDays(1);
        repo.refresh(tomorrow);
        reopen();
        Task closed = repo.task(task.id());
        assertEquals(Task.Status.CANCELLED, closed.status());
        assertThrows(IOException.class, () -> repo.status(task.id(), Task.Status.OPEN, null, tomorrow));
        repo.save(closed, closed.changeStatus(Task.Status.DONE, TODAY, tomorrow), null, tomorrow);
        reopen();
        var done = repo.task(task.id());
        assertEquals(Task.Status.DONE, done.status());
        assertEquals(TODAY, done.closedOn());
        var cleared = done.edit(done.title(), done.details(), done.motivation(), null,
                done.indexOnClose(), done.location(), done.comments(), done.links());
        repo.save(done, cleared.changeStatus(Task.Status.OPEN, null, tomorrow), null, tomorrow);
        assertEquals(Task.Status.OPEN, repo.task(task.id()).status());
    }

    @Test public void allClosedStatusesLeaveBacklogAndAnUnexpiredTaskCanBeReopened() throws Exception {
        for (Task.Status status : List.of(Task.Status.DONE, Task.Status.CANCELLED)) {
            Task task = create("Проверка " + status, "Дача", TODAY);
            repo.status(task.id(), status, TODAY, NOW);
            reopen();
            assertEquals(List.of(), board().searchBacklog("Проверка", Set.of("Дача"), false));
            assertFalse(vault.read(Paths.BACKLOG).contains(task.id().toString()));
            assertTrue(cardIds(closed(TODAY)).contains(task.id()));
        }
        Task task = create("До конца дня", "Дача", TODAY);
        repo.status(task.id(), Task.Status.DONE, TODAY, NOW);
        repo.status(task.id(), Task.Status.OPEN, null, NOW.plusMinutes(1));
        assertEquals(List.of(task.id()), ids(board().searchBacklog("До конца", Set.of("Дача"), true)));
        assertTrue(board().searchBacklog("До конца", Set.of("Дача"), false).isEmpty());
    }

    @Test public void reopeningUsesClosureDayEvenForBackdatedTasks() throws Exception {
        for (var status : List.of(Task.Status.DONE, Task.Status.CANCELLED)) {
            var task = create("Закрыта задним числом");
            repo.schedule(task.id(), TODAY, true, NOW);
            repo.status(task.id(), status, TODAY.minusDays(1), NOW);
            create("Другая задача");
            reopen();
            repo.status(task.id(), Task.Status.OPEN, null, NOW.plusMinutes(1));
            reopen();
            assertEquals(task.id(), ids(board().searchBacklog("", Set.of(), false)).get(0));
            assertTrue(board().upcoming(task.id()).isEmpty());
            assertTrue(closed(TODAY.minusDays(1)).isEmpty());
            assertNull(vault.read(Paths.plan(TODAY)));
        }
    }

    @Test public void editorReopensTodayWithPlanAndHonorsExplicitChoice() throws Exception {
        var task = create("Закрыта сегодня");
        repo.status(task.id(), Task.Status.DONE, TODAY, NOW);
        var done = repo.task(task.id());
        assertNull(done.planOnReopen(TODAY.plusDays(1)));
        assertEquals(TODAY, done.planOnReopen(TODAY));
        repo.save(done, done.changeStatus(Task.Status.OPEN, null, NOW), null, done.planOnReopen(TODAY), NOW);
        reopen();
        assertEquals(List.of(TODAY), board().upcoming(task.id()));
        assertEquals(List.of(task.id()), Markdown.index(vault.read(Paths.plan(TODAY)), "План"));
        assertTrue(repo.task(task.id()).comments().get(0).text().contains("Дата плана изменена"));
        assertTrue(closed(TODAY).isEmpty());
        repo.status(task.id(), Task.Status.CANCELLED, TODAY, NOW);
        var cancelled = repo.task(task.id());
        repo.save(cancelled, cancelled.changeStatus(Task.Status.OPEN, null, NOW), null, TODAY.plusDays(2), NOW);
        assertEquals(List.of(TODAY.plusDays(2)), board().upcoming(task.id()));
        assertNull(vault.read(Paths.plan(TODAY)));
    }

    @Test public void expiresAfterDeadlineAndProducesOnlyOneOpenTaskPerTrigger() throws Exception {
        var meter = new Trigger(UUID.randomUUID(), "Календарная задача", Task.NO_LOCATION, Trigger.Mode.CALENDAR,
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
        var trigger = new Trigger(UUID.randomUUID(), "Раз в две недели", Task.NO_LOCATION, Trigger.Mode.CALENDAR,
                Trigger.Unit.WEEKS, 2, start, null);
        repo.saveTrigger(trigger, NOW);
        reopen();
        Trigger stored = board().triggers.get(0);
        assertEquals(trigger, stored);
        assertEquals(LocalDate.of(2027, 1, 8), stored.nextSlot(LocalDate.of(2027, 1, 7), null, id -> false));
        var today = LocalDate.of(2027, 1, 8);
        assertEquals(today, stored.nextSlot(today, null, id -> false));
        assertEquals(today.plusWeeks(2), stored.nextSlot(today, null, stored.occurrence(today)::equals));
    }

    @Test public void earlyCalendarCompletionKeepsEndOfMonthSchedule() throws Exception {
        var firstDate = LocalDate.of(2027, 1, 31);
        var trigger = new Trigger(UUID.randomUUID(), "Последний день месяца", Task.NO_LOCATION,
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
        var trigger = new Trigger(UUID.randomUUID(), "Неделя после выполнения", Task.NO_LOCATION,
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
        assertEquals(LocalDate.parse("2025-02-28"), annual.nextSlot(LocalDate.parse("2025-02-27"), null, id -> false));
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

    @Test public void legacyAnywhereIsAnUnsetLocationOutsideTheFilterList() throws Exception {
        var unset = create("Без места");
        var work = create("Рабочая", "Работа", null);
        var trigger = new Trigger(UUID.randomUUID(), "Повтор без места", Task.NO_LOCATION, Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY.plusDays(1), null);
        repo.saveTrigger(trigger, NOW);
        vault.write(Paths.LOCATIONS, "# Местоположения\n\n- Любое\n- Работа\n");
        var oldField = "location: \"Любое\"\n";
        var taskPath = Paths.task(unset);
        var triggerPath = Paths.trigger(trigger.id());
        assertFalse(vault.read(taskPath).contains("location:"));
        assertFalse(vault.read(triggerPath).contains("location:"));
        vault.write(taskPath, vault.read(taskPath).replaceFirst("---\n", "---\n" + oldField));
        vault.write(triggerPath, vault.read(triggerPath).replaceFirst("---\n", "---\n" + oldField));

        reopen();
        assertEquals(List.of("Работа"), board().locations);
        assertEquals(Task.NO_LOCATION, repo.task(unset.id()).location());
        assertEquals(Task.NO_LOCATION, board().triggers.get(0).location());
        assertEquals(Set.of(unset.id(), work.id()), Set.copyOf(ids(board().searchBacklog("", Set.of(), false))));
        assertEquals(List.of(work.id()), ids(board().searchBacklog("", Set.of("Работа"), false)));
        assertThrows(IOException.class, () -> repo.locations(List.of("Любое")));
        repo.locations(List.of());
        reopen();
        assertTrue(board().locations.isEmpty());
        assertEquals(Task.NO_LOCATION, repo.task(work.id()).location());
        assertFalse(vault.read(Paths.task(work)).contains("location:"));
    }

    @Test public void reorderWritesOnlyIndexAndRemovedLocationFallsBackToAnywhere() throws Exception {
        Task first = create("Первый", "Дача", null);
        var trigger = new Trigger(UUID.randomUUID(), "Тест местоположения", "Дача", Trigger.Mode.CALENDAR,
                Trigger.Unit.DAYS, 1, TODAY, null);
        repo.saveTrigger(trigger, NOW);
        create("Второй");
        vault.written.clear();
        repo.move(first.id(), null, null);
        assertEquals(List.of(Paths.BACKLOG), vault.written);
        repo.locations(List.of("Работа"));
        reopen();
        assertEquals(Task.NO_LOCATION, repo.task(first.id()).location());
        assertEquals(Task.NO_LOCATION, board().triggers.get(0).location());
    }

    @Test public void journalRejectsPathsOutsideTrackerBeforeAnyMutation() throws Exception {
        var journal = new Journal(vault, vault);
        vault.written.clear();
        vault.readFiles.clear();
        for (String path : List.of("Дневник/заметка.md", "Tracker-old/Планы.md", "Tracker/../заметка.md")) {
            assertThrows(IOException.class, () -> journal.commit(List.of(
                    new Journal.Change(Paths.PLANS, null, "Тест"), new Journal.Change(path, "Текст", null))));
        }
        assertTrue(vault.readFiles.isEmpty());
        assertTrue(vault.written.isEmpty());
        assertNull(vault.payload);
    }

    @Test public void cleanupResumesAfterInterruptedIndexRepair() throws Exception {
        var task = create("Обычная задача");
        String conflict = Paths.ROOT + "/Планы.sync-conflict.md";
        vault.write(conflict, "Копия");
        vault.write(Paths.BACKLOG, "Повреждено");
        vault.failing = Paths.BACKLOG;
        assertThrows(IOException.class, () -> repo.synchronize(TODAY));
        assertEquals("Копия", vault.read(conflict));
        vault.failing = null;
        reopen();
        assertNull(vault.read(conflict));
        assertEquals(task, repo.task(task.id()));
        assertNull(vault.payload);
    }

    private static String legacyPlans(Map<LocalDate, List<UUID>> days) {
        var out = new StringBuilder("# ").append("Планы").append("\n\n");
        days.forEach((day, ids) -> ids.forEach(id -> out.append("- ").append(day).append(' ').append(id).append('\n')));
        return out.toString();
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

    private Task create(String title) throws Exception { return create(title, "Любое", null); }

    private Task create(String title, String place, LocalDate due) throws Exception {
        Task task = Task.create(UUID.randomUUID(), title, place, NOW, due, null);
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
