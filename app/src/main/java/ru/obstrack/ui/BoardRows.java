package ru.obstrack.ui;

import static java.util.stream.Collectors.toList;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

import ru.obstrack.R;
import ru.obstrack.core.Board.Card;
import ru.obstrack.core.Board.PlanKind;
import ru.obstrack.core.Task;

final class BoardRows extends RecyclerView.Adapter<BoardRows.Holder> {
    interface Actions {
        void edit(Card task);
        boolean startDrag(RecyclerView.ViewHolder holder);
        void primaryAction(Card task);
        void statusMenu(Card task);
        void toggleClosed();
    }

    record Row(Card task, String label, PlanKind kind, boolean closedExpanded, boolean statusLocked, boolean backlog, int type) {
        static Row task(Card task, String hint, PlanKind kind, boolean statusLocked, boolean backlog) {
            return new Row(task, hint, kind, false, statusLocked, backlog, 0);
        }
        static Row heading(String title, boolean closedExpanded) { return new Row(null, title, PlanKind.ORDINARY, closedExpanded, false, false, 1); }
        static Row message(String title) { return new Row(null, title, PlanKind.ORDINARY, false, false, false, 2); }
        static Row date(String title) { return new Row(null, title, PlanKind.ORDINARY, false, false, false, 3); }
        Object key() { return type == 3 ? label : task == null ? type : task.id(); }
    }

    private final Actions actions;
    private final ArrayList<Row> items = new ArrayList<>();

    BoardRows(Actions actions) { this.actions = actions; }

    @Override public int getItemViewType(int position) { return items.get(position).type; }
    @Override public int getItemCount() { return items.size(); }

    @Override public Holder onCreateViewHolder(ViewGroup parent, int type) {
        return new Holder(parent, type, actions);
    }

    @Override public void onBindViewHolder(Holder holder, int position) { holder.bind(items.get(position)); }

    Card taskAt(int position) {
        return position < 0 || position >= items.size() ? null : items.get(position).task();
    }

    void replace(List<Row> rows) {
        var previous = List.copyOf(items);
        var changes = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return previous.size(); }
            @Override public int getNewListSize() { return rows.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return previous.get(oldPos).key().equals(rows.get(newPos).key());
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                return previous.get(oldPos).equals(rows.get(newPos));
            }
        });
        items.clear();
        items.addAll(rows);
        changes.dispatchUpdatesTo(this);
    }

    List<Card> taskOrder() { return items.stream().map(Row::task).collect(toList()); }

    void append(List<Row> rows) {
        int start = items.size();
        items.addAll(rows);
        notifyItemRangeInserted(start, rows.size());
    }

    void move(int source, int destination) {
        items.add(destination, items.remove(source));
        notifyItemMoved(source, destination);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final TextView title;
        private TextView hint;
        private Drawable searchIcon;
        private ImageButton closedToggle;
        private ImageButton primary;
        private Row row;

        Holder(ViewGroup parent, int type, Actions actions) {
            super(Ui.row(parent.getContext()));
            var context = parent.getContext();
            var container = (LinearLayout) itemView;
            var params = new RecyclerView.LayoutParams(Ui.MATCH, Ui.WRAP);
            params.bottomMargin = Ui.dp(context, 8);
            container.setLayoutParams(params);
            if (type != 0) {
                title = type == 1 ? Ui.action(context, "", actions::toggleClosed) : Ui.label(context, "", 15);
                if (type == 1) {
                    closedToggle = Ui.icon(context, R.drawable.ic_right, "Показать завершённые задачи", actions::toggleClosed);
                    Ui.icon(container, closedToggle);
                    Ui.add(container, title, 0, Ui.WRAP, 1);
                } else if (type == 3) {
                    title.setTextColor(Ui.ACCENT);
                    title.setTypeface(null, Typeface.BOLD);
                    title.setAccessibilityHeading(true);
                    Ui.pad(title, 12, 2);
                    container.addView(title);
                } else {
                    Ui.pad(title, 8, 8);
                    container.addView(title);
                }
                return;
            }

            container.setBackground(Ui.surface());
            var text = Ui.column(context);
            text.setMinimumHeight(Ui.dp(context, 48));
            text.setGravity(android.view.Gravity.CENTER_VERTICAL);
            Ui.selectable(text);
            text.setPaddingRelative(Ui.dp(context, 12), 0, 0, 0);
            title = Ui.label(context, "", 16);
            text.addView(title);
            hint = Ui.label(context, "", 12);
            text.addView(hint, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
            hint.setCompoundDrawablePadding(Ui.dp(context, 4));
            searchIcon = context.getDrawable(R.drawable.ic_search).mutate();
            int iconSize = Ui.dp(context, 12);
            searchIcon.setBounds(0, 0, iconSize, iconSize);
            text.setOnClickListener(v -> actions.edit(row.task));
            text.setOnLongClickListener(v -> actions.startDrag(this));
            Ui.add(container, text, 0, Ui.WRAP, 1);
            primary = Ui.icon(context, R.drawable.ic_complete, "Сделано", () -> actions.primaryAction(row.task));
            primary.setOnLongClickListener(v -> {
                actions.statusMenu(row.task);
                return true;
            });
            Ui.icon(container, primary);
        }

        void bind(Row value) {
            row = value;
            if (row.type != 0) {
                title.setText(row.label);
                if (row.type == 1) {
                    closedToggle.setImageResource(row.closedExpanded ? R.drawable.ic_down : R.drawable.ic_right);
                    closedToggle.setContentDescription(row.closedExpanded ? "Свернуть завершённые задачи" : "Показать завершённые задачи");
                }
                return;
            }
            Card task = row.task;
            title.setText(task.title());
            title.setStateDescription(task.status() == Task.Status.OPEN ? null : task.status().label);
            int openColor = switch (row.kind) {
                case ON_DEADLINE -> Ui.ACCENT;
                case URGENT -> Ui.RED;
                case ORDINARY -> Ui.TEXT;
            };
            title.setTypeface(null, row.kind != PlanKind.ORDINARY ? Typeface.BOLD : Typeface.NORMAL);
            title.setTextColor(switch (task.status()) {
                case OPEN -> openColor;
                case DONE -> Ui.SOLVED;
                case CANCELLED -> Ui.SECONDARY;
            });
            hint.setText(row.label);
            boolean showSearch = task.indexOnClose();
            int color = row.kind == PlanKind.ORDINARY ? Ui.SECONDARY : openColor;
            hint.setVisibility(row.label.isEmpty() && !showSearch ? View.GONE : View.VISIBLE);
            hint.setTextColor(color);
            searchIcon.setTint(color);
            hint.setCompoundDrawablesRelative(null, null, showSearch ? searchIcon : null, null);
            hint.setContentDescription(showSearch
                    ? (row.label.isEmpty() ? "" : row.label + " · ") + "Добавить в поиск после закрытия"
                    : null);
            primary.setVisibility(!row.backlog && row.statusLocked ? View.INVISIBLE : View.VISIBLE);
            primary.setLongClickable(!row.backlog);
            if (row.backlog) {
                primary.setImageResource(R.drawable.ic_schedule_today);
                primary.setContentDescription("Выбрать дату плана");
            } else {
                primary.setImageResource(task.status() == Task.Status.OPEN ? R.drawable.ic_complete : R.drawable.ic_reopen);
                primary.setContentDescription(task.status() == Task.Status.OPEN
                        ? "Отметить сделанным" : "Отметить несделанным");
            }
        }
    }
}
