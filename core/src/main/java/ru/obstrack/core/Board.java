package ru.obstrack.core;

import static java.util.stream.Collectors.toList;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class Board {
    public static final int PAGE_SIZE = 30;
    private static final long URGENT_DAYS = 7;
    private final Map<UUID, Task> tasks;
    private final Map<UUID, BacklogIndex.Entry> openIndex;
    private final List<UUID> backlog;
    private final Map<LocalDate, List<UUID>> plans;
    private final Map<LocalDate, List<ResultsIndex.Entry>> results;
    private final Map<UUID, List<LocalDate>> upcoming;
    private final Map<UUID, String> titles;
    private final Map<UUID, ClosedIndex.Entry> closedIndex;
    private final LocalDate today;
    public final List<String> locations;
    public final List<Trigger> triggers;

    Board(VaultData data, LocalDate today) {
        this.today = today;
        tasks = Map.copyOf(data.tasks);
        openIndex = Map.copyOf(data.openIndex);
        backlog = List.copyOf(data.backlog);
        plans = Map.copyOf(data.plans);
        results = Map.copyOf(data.results);
        locations = List.copyOf(data.locations);
        triggers = data.triggers.values().stream().sorted(Comparator.comparing(Trigger::title)).collect(toList());
        closedIndex = data.closedIndex;
        titles = new HashMap<>();
        for (UUID id : backlog) titles.put(id, normalize(openIndex.get(id).title()));
        data.closedIndex.forEach((id, entry) -> titles.put(id, normalize(entry.title())));
        upcoming = new LinkedHashMap<>();
        // Stable date sort retains backlog order within a day, independent of План.md.
        backlog.stream().map(openIndex::get)
                .filter(entry -> entry.planned() != null && !entry.planned().isBefore(today))
                .sorted(Comparator.comparing(BacklogIndex.Entry::planned))
                .forEach(entry -> upcoming.put(entry.id(), List.of(entry.planned())));
    }

    public LocalDate today() { return today; }

    public Task task(UUID id) { return tasks.get(id); }

    public record Card(UUID id, String title, Task.Status status, LocalDate due,
                       String location, boolean indexOnClose, Task task) {
        public boolean deadlinePassed(LocalDate today) { return due != null && today.isAfter(due); }
    }

    public Card card(UUID id) {
        var open = openIndex.get(id);
        var task = tasks.get(id);
        if (open != null) {
            boolean indexOnClose = task != null ? task.indexOnClose() : Boolean.TRUE.equals(open.indexOnClose());
            return new Card(id, open.title(), Task.Status.OPEN, open.due(), open.location(), indexOnClose, task);
        }
        var entry = closedIndex.get(id);
        if (entry != null)
            return new Card(id, entry.title(), entry.status(), entry.due(), entry.location(), false, task);
        return task == null ? null
                : new Card(id, task.title(), task.status(), task.due(), task.location(), false, task);
    }

    public List<LocalDate> upcoming(UUID id) { return upcoming.getOrDefault(id, List.of()); }

    public LocalDate preferredPlan(UUID id, LocalDate openedDay, LocalDate currentDate) {
        var dates = upcoming(id);
        if (openedDay != null && !openedDay.isBefore(currentDate) && dates.contains(openedDay)) return openedDay;
        return dates.stream().filter(date -> !date.isBefore(currentDate)).findFirst().orElse(null);
    }

    public List<Card> planned(LocalDate date) {
        return plans.getOrDefault(date, List.of()).stream().filter(openIndex::containsKey).map(this::card).collect(toList());
    }

    public List<Card> closed(LocalDate date) {
        return results.getOrDefault(date, List.of()).stream().map(entry -> new Card(entry.id(), entry.title(),
                entry.status(), entry.due(), locations.contains(entry.location()) ? entry.location() : Task.NO_LOCATION,
                false, tasks.get(entry.id()))).collect(toList());
    }

    public record DayView(boolean past, List<Card> planned, List<Card> finished) {}

    public DayView dayView(LocalDate date, LocalDate currentDate) {
        boolean past = date.isBefore(currentDate);
        return new DayView(past, past ? List.of() : planned(date), closed(date));
    }

    public boolean matchesPlanning(Card task, boolean scheduledOnly) {
        return task.status() == Task.Status.OPEN && upcoming.containsKey(task.id()) == scheduledOnly;
    }

    public List<Card> searchBacklog(String query, Set<String> places, boolean scheduledOnly) {
        String key = normalize(query.strip());
        if (scheduledOnly) {
            return upcoming.keySet().stream().filter(openIndex::containsKey)
                    .filter(id -> places.isEmpty() || places.contains(openIndex.get(id).location()))
                    .filter(id -> rank(titles.get(id), key) >= 0)
                    .map(this::card).collect(toList());
        }
        var matches = new ArrayList<Match>();
        for (UUID id : backlog) {
            Card task = card(id);
            if (!matchesPlanning(task, false)) continue;
            if (!places.isEmpty() && !places.contains(task.location())) continue;
            int match = rank(titles.get(id), key);
            if (match >= 0) matches.add(new Match(task, match, daysLeft(task)));
        }
        matches.sort(Comparator.comparingInt(Match::rank)
                .thenComparingInt(match -> match.days <= URGENT_DAYS ? 0 : 1));
        return matches.stream().map(Match::task).collect(toList());
    }

    public boolean isIndexedClosed(UUID id) { return closedIndex.containsKey(id); }

    public List<Card> searchClosed(String query, Set<String> places) {
        String key = normalize(query.strip());
        return closedIndex.values().stream()
                .filter(entry -> places.isEmpty() || places.contains(entry.location()))
                .map(entry -> new LinkMatch(entry.id(), rank(titles.get(entry.id()), key)))
                .filter(match -> match.rank() >= 0)
                .sorted(Comparator.comparingInt(LinkMatch::rank)
                        .thenComparing(match -> closedIndex.get(match.id()).date(), Comparator.reverseOrder())
                        .thenComparing(LinkMatch::id))
                .map(match -> card(match.id())).collect(toList());
    }

    public List<Card> searchLinks(String query, UUID source, Set<UUID> linked) {
        String key = normalize(query.strip());
        return titles.keySet().stream().filter(id -> !id.equals(source) && !linked.contains(id))
                .map(id -> {
                    String title = titles.get(id);
                    int ranking = rank(title, key);
                    return new LinkMatch(id, ranking < 0 || title.equals(key) ? ranking : ranking + 1);
                })
                .filter(match -> match.rank >= 0)
                .sorted(Comparator.comparingInt(LinkMatch::rank).thenComparing(match -> titles.get(match.id))
                        .thenComparing(LinkMatch::id))
                .limit(30).map(match -> card(match.id)).collect(toList());
    }

    private record LinkMatch(UUID id, int rank) {}

    public long daysLeft(Card task) {
        return task.due() == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(today, task.due());
    }

    public enum PlanKind { ORDINARY, URGENT, ON_DEADLINE }

    public static boolean isEvent(LocalDate planned, LocalDate due) {
        return planned != null && planned.equals(due);
    }

    public static LocalDate eventDate(LocalDate planned, LocalDate due, LocalDate today) {
        if (planned != null && !planned.isBefore(today)) return planned;
        return due != null && !due.isBefore(today) ? due : today;
    }

    public static PlanKind planKind(LocalDate planned, LocalDate due) {
        if (isEvent(planned, due)) return PlanKind.ON_DEADLINE;
        if (due != null && ChronoUnit.DAYS.between(planned, due) <= URGENT_DAYS) return PlanKind.URGENT;
        return PlanKind.ORDINARY;
    }

    public boolean urgent(Card task) { return daysLeft(task) <= URGENT_DAYS; }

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

    private record Match(Card task, int rank, long days) {}
}
