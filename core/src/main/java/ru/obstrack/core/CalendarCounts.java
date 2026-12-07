package ru.obstrack.core;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

/** Reads the files for displayed calendar days without loading the closed archive. */
public final class CalendarCounts {
    public record DayCounts(int planned, int solved, int otherClosed, boolean oldResults) {
        public DayCounts(int planned, int solved, int otherClosed) {
            this(planned, solved, otherClosed, false);
        }
    }

    private final Storage storage;
    private Set<UUID> open;

    public CalendarCounts(Storage storage) { this.storage = storage; }

    public DayCounts read(LocalDate date, LocalDate today) throws IOException {
        var children = storage.children(Paths.day(date));
        if (children == null) return new DayCounts(0, 0, 0);

        int planned = 0;
        if (!date.isBefore(today) && children.containsKey("План.md")) {
            String path = Paths.plan(date);
            String markdown = storage.read(path);
            if (markdown != null) {
                if (open == null) open = Set.copyOf(BacklogIndex.read(storage.read(Paths.BACKLOG)).keySet());
                planned = (int) Markdown.index(markdown, VaultData.PLAN_HEADING).stream()
                        .distinct().filter(open::contains).count();
            }
        }

        int solved = 0;
        int other = 0;
        if (!date.isAfter(today) && children.containsKey("Итоги.md")) {
            String markdown = storage.read(Paths.results(date));
            if (markdown != null) {
                var statuses = ResultsIndex.read(markdown).values();
                if (statuses.contains(null)) return new DayCounts(planned, 0, 0, true);
                for (Task.Status status : statuses) {
                    if (status == Task.Status.DONE) solved++;
                    else other++;
                }
            }
        }
        return new DayCounts(planned, solved, other);
    }
}
