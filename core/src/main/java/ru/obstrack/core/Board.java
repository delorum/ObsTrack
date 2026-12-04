package ru.obstrack.core;

import static java.util.stream.Collectors.toList;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class Board {
    public static final int PAGE_SIZE = 30;
    private static final long URGENT_DAYS = 8;
    private final Map<UUID, Task> tasks;
    private final List<UUID> backlog;
    private final Map<LocalDate, List<UUID>> plans;
    private final Map<LocalDate, List<UUID>> results;
    private final Map<UUID, List<LocalDate>> upcoming;
    private final Map<UUID, String> titles;
    private final LocalDate today;
    public final List<String> locations;
    public final List<Trigger> triggers;

    Board(VaultData data, LocalDate today) {
        this.today = today;
        tasks = Map.copyOf(data.tasks);
        backlog = List.copyOf(data.backlog);
        plans = Map.copyOf(data.plans);
        results = Map.copyOf(data.results);
        locations = List.copyOf(data.locations);
        triggers = data.triggers.values().stream().sorted(Comparator.comparing(Trigger::title)).collect(toList());
        titles = new HashMap<>();
        for (UUID id : backlog) titles.put(id, normalize(tasks.get(id).title()));
        data.closedIndex.forEach((id, entry) -> titles.put(id, normalize(entry.title())));
        upcoming = new HashMap<>();
        data.plans.forEach((date, ids) -> {
            if (!date.isBefore(today))
                ids.forEach(id -> upcoming.computeIfAbsent(id, key -> new ArrayList<>()).add(date));
        });
        upcoming.replaceAll((id, dates) -> List.copyOf(dates));
    }

    public LocalDate today() { return today; }

    public Task task(UUID id) { return tasks.get(id); }
    public List<LocalDate> upcoming(UUID id) { return upcoming.getOrDefault(id, List.of()); }

    public LocalDate preferredPlan(UUID id, LocalDate openedDay, LocalDate currentDate) {
        var dates = upcoming(id);
        if (openedDay != null && !openedDay.isBefore(currentDate) && dates.contains(openedDay)) return openedDay;
        return dates.stream().filter(date -> !date.isBefore(currentDate)).findFirst().orElse(null);
    }

    public List<Task> planned(LocalDate date) {
        return plans.getOrDefault(date, List.of()).stream().map(tasks::get)
                .filter(task -> task.status() == Task.Status.OPEN).collect(toList());
    }

    public List<Task> closed(LocalDate date) {
        return results.getOrDefault(date, List.of()).stream().map(tasks::get).collect(toList());
    }

    public record DayView(boolean past, List<Task> planned, List<Task> finished) {}

    public DayView dayView(LocalDate date, LocalDate currentDate) {
        boolean past = date.isBefore(currentDate);
        var finished = closed(date);
        if (past) finished = finished.stream().filter(task -> task.status() == Task.Status.DONE).collect(toList());
        return new DayView(past, past ? List.of() : planned(date), finished);
    }

    public record DayCounts(int planned, int solved, int otherClosed) {}

    public DayCounts dayCounts(LocalDate date, LocalDate currentDate) {
        int open = 0;
        if (!date.isBefore(currentDate)) {
            for (UUID id : plans.getOrDefault(date, List.of()))
                if (tasks.get(id).status() == Task.Status.OPEN) open++;
        }
        if (date.isAfter(currentDate)) return new DayCounts(open, 0, 0);
        var closed = results.getOrDefault(date, List.of());
        int solved = 0;
        for (UUID id : closed) if (tasks.get(id).status() == Task.Status.DONE) solved++;
        return new DayCounts(open, solved, closed.size() - solved);
    }

    public boolean matchesPlanning(Task task, boolean scheduledOnly) {
        return task.status() == Task.Status.OPEN && upcoming.containsKey(task.id()) == scheduledOnly;
    }

    public List<Task> searchBacklog(String query, Set<String> places, boolean scheduledOnly) {
        String key = normalize(query.strip());
        var matches = new ArrayList<Match>();
        for (UUID id : backlog) {
            Task task = tasks.get(id);
            if (!matchesPlanning(task, scheduledOnly)) continue;
            if (task.after() != null && !today.isAfter(task.after())) continue;
            if (!places.isEmpty() && !places.contains(task.location())) continue;
            int match = rank(titles.get(id), key);
            if (match >= 0) matches.add(new Match(task, match, daysLeft(task)));
        }
        matches.sort(Comparator.comparingInt(Match::rank)
                .thenComparingInt(match -> match.days < URGENT_DAYS ? 0 : 1));
        return matches.stream().map(Match::task).collect(toList());
    }

    public List<Task> searchLinks(String query, UUID source, Set<UUID> linked) {
        String key = normalize(query.strip());
        return tasks.values().stream().filter(task -> !task.id().equals(source) && !linked.contains(task.id()))
                .map(task -> {
                    String title = titles.get(task.id());
                    int ranking = rank(title, key);
                    return new Match(task, ranking < 0 || title.equals(key) ? ranking : ranking + 1, Long.MAX_VALUE);
                })
                .filter(match -> match.rank >= 0)
                .sorted(Comparator.comparingInt(Match::rank)
                        .thenComparing(match -> titles.get(match.task.id())))
                .limit(30).map(Match::task).collect(toList());
    }

    public long daysLeft(Task task) {
        return task.due() == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(today, task.due());
    }

    public boolean urgent(Task task) { return daysLeft(task) < URGENT_DAYS; }

    private static String normalize(String value) { return value.toLowerCase(Locale.ROOT).replace('ё', 'е'); }

    private static int rank(String title, String query) {
        if (title.startsWith(query)) return 0;
        int offset = 0;
        for (int i = 0; i < query.length(); i++) {
            offset = title.indexOf(query.charAt(i), offset);
            if (offset == -1) return -1;
            offset++;
        }
        return 1;
    }

    private record Match(Task task, int rank, long days) {}
}
