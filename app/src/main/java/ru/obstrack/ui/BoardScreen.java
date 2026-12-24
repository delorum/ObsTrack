package ru.obstrack.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.switchmaterial.SwitchMaterial;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

import ru.obstrack.R;
import ru.obstrack.core.Board;
import ru.obstrack.core.Board.Card;
import ru.obstrack.core.Board.PlanKind;
import ru.obstrack.core.Task;

public final class BoardScreen implements BoardRows.Actions {
    public interface Actions extends CalendarDialog.MonthLoader {
        void edit(Card task, LocalDate openedDay);
        void status(UUID id, Task.Status status);
        void schedule(Card task, LocalDate date, boolean add);
        void reschedule(Card task, LocalDate from, LocalDate to);
        void openDay(LocalDate date);
        void move(Card task, Card target, LocalDate date);
        void refresh();
        void settings();
    }

    private static final DateTimeFormatter PLAN_DATE = DateTimeFormatter.ofPattern("dd.MM.yy");
    private static final List<String> WEEKDAYS = List.of("пн", "вт", "ср", "чт", "пт", "сб", "вс");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", new Locale("ru"));
    private final Context context;
    private final Actions actions;
    private final Executor searchWorker;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root;
    private final TextView heading;
    private final LinearLayout dayBar;
    private final TextView dateLabel;
    private final TextView expirationProgress;
    private final CoordinatorLayout content;
    private final AppBarLayout filterBar;
    private final RecyclerView list;
    private final BoardRows rows;
    private final ItemTouchHelper gestures;
    private final Set<String> placeFilter = new LinkedHashSet<>();
    private final android.widget.ImageButton filters;
    private Board board;
    private LocalDate day = LocalDate.now();
    private boolean backlog;
    enum SearchMode {
        BACKLOG, SCHEDULED, CLOSED;

        SearchMode withSwitch(SearchMode option, boolean enabled) {
            if (enabled) return option;
            return this == option ? BACKLOG : this;
        }
    }

    private SearchMode searchMode = SearchMode.BACKLOG;
    private boolean closedExpanded = true;
    private String query = "";
    private int pageSize = Board.PAGE_SIZE;
    private List<Card> matches = List.of();
    private int searchRevision;
    private boolean searching;
    private boolean busy;

    public BoardScreen(Context context, Actions actions, Executor searchWorker) {
        this.context = context;
        this.actions = actions;
        this.searchWorker = searchWorker;
        root = Ui.column(context);
        root.setBackgroundColor(Ui.BACKGROUND);

        var toolbar = Ui.row(context);
        Ui.pad(toolbar, 10, 0);
        heading = Ui.label(context, "ObsTrack", 19);
        heading.setSingleLine();
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.add(toolbar, heading, 0, Ui.WRAP, 1);
        var toggle = Ui.icon(context, R.drawable.ic_list, "Открыть бэклог", () -> {
            backlog = !backlog;
            displayMode();
            if (!backlog) actions.openDay(day);
        });
        Ui.icon(toolbar, toggle);
        Ui.icon(toolbar, Ui.icon(context, R.drawable.ic_add, "Новая задача",
                () -> actions.edit(null, visibleDay())));
        Ui.icon(toolbar, Ui.icon(context, R.drawable.ic_refresh, "Обновить", actions::refresh));
        Ui.icon(toolbar, Ui.icon(context, R.drawable.ic_settings, "Настройки", actions::settings));
        root.addView(toolbar);
        expirationProgress = Ui.label(context, "", 13);
        expirationProgress.setTextColor(Ui.SECONDARY);
        Ui.pad(expirationProgress, 10, 4);
        expirationProgress.setVisibility(View.GONE);
        root.addView(expirationProgress);

        dayBar = Ui.row(context);
        Ui.pad(dayBar, 10, 0);
        Ui.icon(dayBar, Ui.icon(context, R.drawable.ic_left, "Предыдущий день", () -> showDay(day.minusDays(1))));
        dateLabel = Ui.action(context, "", () -> CalendarDialog.show(context, day, false, actions, null, null, this::showDay));
        dateLabel.setGravity(Gravity.CENTER);
        Ui.add(dayBar, dateLabel, 0, Ui.WRAP, 1);
        Ui.icon(dayBar, Ui.icon(context, R.drawable.ic_right, "Следующий день", () -> showDay(day.plusDays(1))));
        root.addView(dayBar);

        content = new CoordinatorLayout(context);
        root.addView(content, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        filterBar = new AppBarLayout(context);
        filterBar.setBackgroundColor(Ui.BACKGROUND);
        var filterRow = Ui.row(context);
        Ui.pad(filterRow, 10, 4);
        var field = Ui.field(context, "Поиск задач", "", false);
        field.input().setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        field.input().setOnEditorActionListener((view, action, event) -> {
            Dialogs.dismissKeyboard(field.input());
            return true;
        });
        Dialogs.changes(field, value -> {
            query = value;
            pageSize = Board.PAGE_SIZE;
            updateSearch(true);
        });
        Ui.add(filterRow, field.layout(), 0, Ui.WRAP, 1);
        Ui.icon(filterRow, Ui.icon(context, R.drawable.ic_clear, "Очистить поиск", () -> field.input().setText("")));
        filters = Ui.icon(context, R.drawable.ic_filter, "Фильтры задач", this::chooseFilters);
        Ui.icon(filterRow, filters);
        var filterParams = new AppBarLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        filterParams.setScrollFlags(AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
                | AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS);
        filterBar.addView(filterRow, filterParams);
        content.addView(filterBar, new CoordinatorLayout.LayoutParams(Ui.MATCH, Ui.WRAP));

        list = new RecyclerView(context);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setClipToPadding(false);
        Ui.pad(list, 10, 8);
        var listParams = new CoordinatorLayout.LayoutParams(Ui.MATCH, Ui.MATCH);
        content.addView(list, listParams);
        rows = new BoardRows(this);
        list.setAdapter(rows);
        gestures = new ItemTouchHelper(new BoardGestures(rows, new BoardGestures.Actions() {
            @Override public boolean enabled() { return !busy && !searching && (!backlog || searchMode != SearchMode.CLOSED); }
            @Override public boolean backlog() { return backlog; }
            @Override public boolean canDrag() { return !backlog || searchMode == SearchMode.BACKLOG && query.isBlank(); }
            @Override public boolean sameGroup(Card first, Card second) {
                return !backlog || board.urgent(first) == board.urgent(second);
            }
            @Override public void move(Card task, Card target) {
                actions.move(task, target, backlog ? null : day);
            }
            @Override public void swiped(Card task) { swipe(task); }
        }));
        gestures.attachToRecyclerView(list);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy <= 0 || !backlog || searching || pageSize >= matches.size()) return;
                var layout = (LinearLayoutManager) list.getLayoutManager();
                if (layout.findLastVisibleItemPosition() >= rows.getItemCount() - 6) {
                    int start = pageSize;
                    int revision = searchRevision;
                    view.post(() -> {
                        if (!backlog || revision != searchRevision || pageSize != start) return;
                        pageSize += Board.PAGE_SIZE;
                        rows.append(searchRows(start));
                    });
                }
            }
        });
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        displayMode();
    }

    public View view() { return root; }

    public void dispose() {
        searchRevision++;
        ui.removeCallbacksAndMessages(null);
    }

    public void busy(boolean value) {
        busy = value;
        root.setAlpha(value ? .76f : 1f);
    }

    public void expirationProgress(int pending) {
        expirationProgress.setVisibility(pending == 0 ? View.GONE : View.VISIBLE);
        if (pending > 0) expirationProgress.setText("Обработка сроков · осталось " + pending);
    }

    public void board(Board value, boolean returnToday) {
        board = value;
        placeFilter.retainAll(value.locations);
        if (returnToday) {
            backlog = false;
            day = value.today();
            displayMode();
        } else {
            // Moving a task can change group order. Wait for the newly sorted results.
            if (backlog && searchMode != SearchMode.SCHEDULED) render();
            updateSearch(false);
        }
    }

    public void restoreRows() { render(); }

    public LocalDate visibleDay() { return backlog ? null : day; }

    private void displayMode() {
        updateHeading();
        var toolbar = (LinearLayout) heading.getParent();
        var toggle = (android.widget.ImageButton) toolbar.getChildAt(1);
        toggle.setImageResource(backlog ? R.drawable.ic_today : R.drawable.ic_list);
        toggle.setContentDescription(backlog ? "Открыть план дня" : "Открыть бэклог");
        dayBar.setVisibility(backlog ? View.GONE : View.VISIBLE);
        filterBar.setVisibility(backlog ? View.VISIBLE : View.GONE);
        var params = (CoordinatorLayout.LayoutParams) list.getLayoutParams();
        if (backlog != (params.getBehavior() != null)) {
            params.setBehavior(backlog ? new AppBarLayout.ScrollingViewBehavior() : null);
            list.setLayoutParams(params);
        }
        if (backlog) filterBar.setExpanded(true, false);
        dateLabel.setText(day.format(DATE));
        list.scrollToPosition(0);
        updateSearch(false);
    }

    private void showDay(LocalDate value) {
        day = value;
        displayMode();
        actions.openDay(day);
    }

    private void updateHeading() {
        heading.setText(!backlog ? "ObsTrack" : searchMode == SearchMode.CLOSED ? "Завершённые" : "Бэклог");
    }

    private SwitchMaterial modeSwitch(String title, SearchMode option) {
        var toggle = new SwitchMaterial(context);
        toggle.setText(title);
        toggle.setTextColor(Ui.TEXT);
        toggle.setMinHeight(Ui.dp(context, 48));
        toggle.setChecked(searchMode == option);
        return toggle;
    }

    private void chooseFilters() {
        if (board == null || busy) return;
        var scroll = new ScrollView(context);
        var content = Ui.column(context);
        Ui.pad(content, 24, 8);
        scroll.addView(content);
        var scheduled = modeSwitch("Запланировано", SearchMode.SCHEDULED);
        var closed = modeSwitch("Завершено", SearchMode.CLOSED);
        SearchMode[] mode = {searchMode};
        scheduled.setOnCheckedChangeListener((button, checked) -> {
            mode[0] = mode[0].withSwitch(SearchMode.SCHEDULED, checked);
            if (checked) closed.setChecked(false);
        });
        closed.setOnCheckedChangeListener((button, checked) -> {
            mode[0] = mode[0].withSwitch(SearchMode.CLOSED, checked);
            if (checked) scheduled.setChecked(false);
        });
        content.addView(scheduled);
        content.addView(closed);

        var draft = new LinkedHashSet<>(placeFilter);
        for (String location : board.locations) {
            var box = new MaterialCheckBox(context);
            box.setText(location);
            box.setTextColor(Ui.TEXT);
            box.setMinHeight(Ui.dp(context, 48));
            box.setChecked(draft.contains(location));
            box.setOnCheckedChangeListener((button, checked) -> {
                if (checked) draft.add(location);
                else draft.remove(location);
            });
            content.addView(box);
        }
        new AlertDialog.Builder(context).setTitle("Фильтры задач").setView(scroll)
                .setPositiveButton("Применить", (dialog, which) -> setFilters(draft, mode[0]))
                .setNeutralButton("Сбросить", (dialog, which) -> setFilters(Set.of(), SearchMode.BACKLOG))
                .setNegativeButton("Отмена", null).show();
    }

    private void setFilters(Set<String> values, SearchMode mode) {
        searchMode = mode;
        placeFilter.clear();
        placeFilter.addAll(values);
        pageSize = Board.PAGE_SIZE;
        updateHeading();
        updateSearch(true);
    }

    private void updateSearch(boolean resetScroll) {
        int revision = ++searchRevision;
        if (board == null) return;
        var filtersLabel = new ArrayList<>(placeFilter);
        if (searchMode == SearchMode.SCHEDULED) filtersLabel.add("Запланировано");
        if (searchMode == SearchMode.CLOSED) filtersLabel.add("Завершено");
        filters.setContentDescription(filtersLabel.isEmpty() ? "Фильтры задач"
                : "Фильтры задач · " + String.join(", ", filtersLabel));
        filters.setAlpha(filtersLabel.isEmpty() ? .7f : 1f);
        if (!backlog) {
            searching = false;
            render();
            return;
        }
        searching = true;
        Board snapshot = board;
        String text = query;
        Set<String> places = Set.copyOf(placeFilter);
        SearchMode mode = searchMode;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(() -> searchWorker.execute(() -> {
            var result = mode == SearchMode.CLOSED ? snapshot.searchClosed(text, places)
                    : snapshot.searchBacklog(text, places, mode == SearchMode.SCHEDULED);
            ui.post(() -> {
                if (revision != searchRevision) return;
                matches = result;
                searching = false;
                boolean keepTop = mode == SearchMode.SCHEDULED && !list.canScrollVertically(-1);
                render();
                if (resetScroll || keepTop)
                    ((LinearLayoutManager) list.getLayoutManager()).scrollToPositionWithOffset(0, 0);
            });
        }), resetScroll ? 100 : 0);
    }

    private void render() {
        if (board == null) return;
        var items = new ArrayList<BoardRows.Row>();
        if (backlog) {
            items.addAll(searchRows(0));
            if (items.isEmpty()) items.add(BoardRows.Row.message(
                    searchMode == SearchMode.CLOSED ? "Завершённые задачи не найдены" : "Задач нет"));
        } else {
            var view = board.dayView(day, LocalDate.now());
            for (Card task : view.planned()) items.add(row(task, false));
            if (view.past() && view.finished().isEmpty())
                items.add(BoardRows.Row.message("За этот день нет завершённых задач"));
            if (!view.past() && view.planned().isEmpty())
                items.add(BoardRows.Row.message("На этот день ничего не запланировано"));
            if (!view.finished().isEmpty()) {
                items.add(BoardRows.Row.heading("Завершено · " + view.finished().size(), closedExpanded));
                if (closedExpanded) for (Card task : view.finished()) items.add(row(task, false));
            }
        }
        rows.replace(items);
    }

    static String planHeading(LocalDate date, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, date);
        String distance = days == 0 ? "сегодня" : days == 1 ? "завтра" : "через " + days + " дн.";
        return date.format(PLAN_DATE) + " " + WEEKDAYS.get(date.getDayOfWeek().getValue() - 1) + " · " + distance;
    }

    private List<BoardRows.Row> searchRows(int start) {
        var items = new ArrayList<BoardRows.Row>();
        boolean scheduled = searchMode == SearchMode.SCHEDULED;
        // A page can start in the middle of a day. Count only tasks towards the page size.
        LocalDate previous = scheduled && start > 0 ? board.upcoming(matches.get(start - 1).id()).get(0) : null;
        for (int i = start; i < Math.min(pageSize, matches.size()); i++) {
            Card task = board.card(matches.get(i).id());
            if (task == null) continue;
            if (searchMode == SearchMode.CLOSED) {
                if (board.isIndexedClosed(task.id())) items.add(row(task, false));
            } else if (board.matchesPlanning(task, scheduled)) {
                if (scheduled) {
                    LocalDate date = board.upcoming(task.id()).get(0);
                    if (!date.equals(previous)) items.add(BoardRows.Row.date(planHeading(date, board.today())));
                    previous = date;
                }
                items.add(row(task, true));
            }
        }
        return items;
    }

    static List<String> taskHints(Card task, long daysLeft) {
        var hints = new ArrayList<String>();
        boolean open = task.status() == Task.Status.OPEN;
        if (!task.location().isEmpty()) hints.add(task.location());
        if (task.due() != null) {
            if (open) {
                hints.add(daysLeft == 0 ? "Срок сегодня" : daysLeft < 0 ? "Срок истёк" : "До срока: " + daysLeft + " дн.");
            } else {
                hints.add("Сделать до: " + task.due());
            }
        }
        return hints;
    }

    private BoardRows.Row row(Card task, boolean withPlans) {
        var dates = withPlans ? board.upcoming(task.id()) : List.<LocalDate>of();
        LocalDate planned = dates.isEmpty() ? null : dates.get(0);
        var hints = taskHints(task, board.daysLeft(task));
        PlanKind kind = PlanKind.ORDINARY;
        if (task.status() == Task.Status.OPEN) {
            if (!backlog) kind = Board.planKind(day, task.due());
            else if (planned != null) kind = Board.planKind(planned, task.due());
            else if (board.urgent(task)) kind = PlanKind.URGENT;
        }
        boolean locked = backlog ? searchMode == SearchMode.CLOSED
                : task.status() != Task.Status.OPEN && task.deadlinePassed(board.today());
        return BoardRows.Row.task(task, String.join(" · ", hints), kind, locked, withPlans);
    }

    @Override public void edit(Card task) { if (!busy) actions.edit(task, backlog ? null : day); }

    @Override public boolean startDrag(RecyclerView.ViewHolder holder) {
        Card task = rows.taskAt(holder.getAdapterPosition());
        if (busy || searching || (backlog && (searchMode != SearchMode.BACKLOG || !query.isBlank()))
                || task == null || task.status() != Task.Status.OPEN) return false;
        gestures.startDrag(holder);
        return true;
    }

    @Override public void primaryAction(Card task) {
        if (busy || (backlog && (searching || searchMode == SearchMode.CLOSED))) return;
        var today = LocalDate.now();
        if (backlog) choosePlanDate(task);
        else if (!task.deadlinePassed(today))
            actions.status(task.id(), task.status() == Task.Status.OPEN ? Task.Status.DONE : Task.Status.OPEN);
    }

    @Override public void statusMenu(Card task) {
        if (busy || backlog || task.deadlinePassed(LocalDate.now())) return;
        if (task.status() != Task.Status.OPEN) {
            Dialogs.menu(context, new String[]{"Не сделано"}, index -> actions.status(task.id(), Task.Status.OPEN));
        } else {
            Dialogs.menu(context, new String[]{"Сделано", "Отменено"}, index ->
                    actions.status(task.id(), index == 0 ? Task.Status.DONE : Task.Status.CANCELLED));
        }
    }

    @Override public void toggleClosed() {
        closedExpanded = !closedExpanded;
        render();
    }

    private void choosePlanDate(Card task) {
        LocalDate from = board.preferredPlan(task.id(), null, LocalDate.now());
        if (from != null) movePlan(task, from);
        else CalendarDialog.show(context, null, false, actions, LocalDate.now(), task.due(),
                date -> actions.schedule(task, date, true));
    }

    private void movePlan(Card task, LocalDate from) {
        LocalDate limit = Board.isEvent(from, task.due()) ? null : task.due();
        CalendarDialog.show(context, from, false, actions, LocalDate.now(), limit, date -> {
            if (!from.equals(date)) actions.reschedule(task, from, date);
        });
    }

    private void swipe(Card task) {
        if (busy) return;
        if (backlog) {
            String[] options = searchMode == SearchMode.SCHEDULED
                    ? new String[]{"Запланировать на сегодня", "Запланировать на другую дату"}
                    : new String[]{"Запланировать на сегодня", "Запланировать на другую дату", "В начало списка"};
            Dialogs.menu(context, options,
                    index -> {
                        if (index == 0) {
                            LocalDate today = LocalDate.now();
                            LocalDate from = board.preferredPlan(task.id(), null, today);
                            if (from != null) actions.reschedule(task, from, today);
                            else actions.schedule(task, today, true);
                        }
                        if (index == 1) choosePlanDate(task);
                        if (index == 2) actions.move(task, null, null);
                    });
        } else {
            LocalDate from = day;
            Dialogs.menu(context, new String[]{"Сделано", "Отменено", "В начало списка", "В другой день", "Вернуть в бэклог"},
                    index -> {
                        if (index == 0) actions.status(task.id(), Task.Status.DONE);
                        if (index == 1) actions.status(task.id(), Task.Status.CANCELLED);
                        if (index == 2) actions.move(task, null, from);
                        if (index == 3) movePlan(task, from);
                        if (index == 4) actions.schedule(task, from, false);
                    });
        }
    }

}
