package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;

/** Reads the files for displayed calendar days without loading the closed archive. */
public final class CalendarCounts {
    public record DayCounts(int planned, int urgent, int onDeadline, int solved, int otherClosed, boolean oldResults) {
        public DayCounts(int planned, int solved, int otherClosed) {
            this(planned, 0, 0, solved, otherClosed, false);
        }
    }

    private final Storage storage;
    private Map<UUID, BacklogIndex.Entry> open;

    public CalendarCounts(Storage storage) { this.storage = storage; }

    public DayCounts read(LocalDate date, LocalDate today) throws IOException {
        var children = storage.children(Paths.day(date));
        if (children == null) return new DayCounts(0, 0, 0);

        int planned = 0;
        int urgent = 0;
        int onDeadline = 0;
        if (!date.isBefore(today) && children.containsKey("План.md")) {
            String path = Paths.plan(date);
            String markdown = storage.read(path);
            if (markdown != null) {
                if (open == null) open = BacklogIndex.read(storage.read(Paths.BACKLOG));
                for (UUID id : new LinkedHashSet<>(Markdown.index(markdown, VaultData.PLAN_HEADING))) {
                    var entry = open.get(id);
                    if (entry == null) continue;
                    switch (Board.planKind(date, entry.due())) {
                        case ON_DEADLINE -> onDeadline++;
                        case URGENT -> urgent++;
                        case ORDINARY -> planned++;
                    }
                }
            }
        }

        int solved = 0;
        int other = 0;
        if (!date.isAfter(today) && children.containsKey("Итоги.md")) {
            String markdown = storage.read(Paths.results(date));
            if (markdown != null) {
                for (var entry : ResultsIndex.read(markdown).values()) {
                    if (entry.status() == null) return new DayCounts(planned, urgent, onDeadline, 0, 0, true);
                    if (entry.status() == Task.Status.DONE) solved++;
                    else other++;
                }
            }
        }
        return new DayCounts(planned, urgent, onDeadline, solved, other, false);
    }
}
