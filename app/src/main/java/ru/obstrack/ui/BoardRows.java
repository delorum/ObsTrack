package ru.obstrack.ui;

import static java.util.stream.Collectors.toList;

import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ru.obstrack.R;
import ru.obstrack.core.Board.Card;
import ru.obstrack.core.Task;

final class BoardRows extends RecyclerView.Adapter<BoardRows.Holder> {
    interface Actions {
        void toggle(Card task);
        void edit(Card task);
        boolean startDrag(RecyclerView.ViewHolder holder);
        void primaryAction(Card task);
        void statusMenu(Card task);
        void toggleClosed();
    }

    record Row(Card task, String label, boolean urgent, boolean expanded, boolean statusLocked, boolean backlog, int type) {
        static Row task(Card task, String hint, boolean urgent, boolean expanded, boolean statusLocked, boolean backlog) {
            return new Row(task, hint, urgent, expanded, statusLocked, backlog, 0);
        }
        static Row heading(String title, boolean expanded) { return new Row(null, title, false, expanded, false, false, 1); }
        static Row message(String title) { return new Row(null, title, false, false, false, false, 2); }
        Object key() { return task == null ? type : task.id(); }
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

    Task taskAt(int position) {
        if (position < 0 || position >= items.size()) return null;
        return body(items.get(position));
    }

    private static Task body(Row row) {
        return row.task == null ? null : row.task.task();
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

    List<Task> taskOrder() { return items.stream().map(BoardRows::body).collect(toList()); }

    void append(List<Row> rows) {
        int start = items.size();
        items.addAll(rows);
        notifyItemRangeInserted(start, rows.size());
    }

    void move(int source, int destination) {
        items.add(destination, items.remove(source));
        notifyItemMoved(source, destination);
    }

    void expand(UUID id, boolean value) {
        for (int pos = 0; pos < items.size(); pos++) {
            var item = items.get(pos);
            if (!id.equals(item.key())) continue;
            items.set(pos, Row.task(item.task, item.label, item.urgent, value, item.statusLocked, item.backlog));
            notifyItemChanged(pos);
            return;
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final LinearLayout container;
        private final TextView title;
        private TextView hint;
        private TextView details;
        private ImageButton expand;
        private ImageButton primary;
        private Row row;

        Holder(ViewGroup parent, int type, Actions actions) {
            super(Ui.column(parent.getContext()));
            var context = parent.getContext();
            container = (LinearLayout) itemView;
            var params = new RecyclerView.LayoutParams(Ui.MATCH, Ui.WRAP);
            params.bottomMargin = Ui.dp(context, 8);
            container.setLayoutParams(params);
            if (type != 0) {
                title = type == 1 ? Ui.action(context, "", actions::toggleClosed) : Ui.label(context, "", 15);
                if (type == 1) {
                    var heading = Ui.row(context);
                    expand = Ui.icon(context, R.drawable.ic_right, "Показать завершённые задачи", actions::toggleClosed);
                    Ui.icon(heading, expand);
                    Ui.add(heading, title, 0, Ui.WRAP, 1);
                    container.addView(heading);
                } else {
                    Ui.pad(title, 8, 8);
                    container.addView(title);
                }
                return;
            }

            container.setBackground(Ui.surface());
            var main = Ui.row(context);
            container.addView(main);
            expand = Ui.icon(context, R.drawable.ic_right, "Подробности", () -> actions.toggle(row.task));
            Ui.icon(main, expand);
            var text = Ui.column(context);
            text.setMinimumHeight(Ui.dp(context, 48));
            text.setGravity(android.view.Gravity.CENTER_VERTICAL);
            Ui.selectable(text);
            title = Ui.label(context, "", 16);
            text.addView(title);
            hint = Ui.label(context, "", 12);
            text.addView(hint);
            text.setOnClickListener(v -> actions.edit(row.task));
            text.setOnLongClickListener(v -> actions.startDrag(this));
            Ui.add(main, text, 0, Ui.WRAP, 1);
            primary = Ui.icon(context, R.drawable.ic_complete, "Сделано", () -> actions.primaryAction(row.task));
            primary.setOnLongClickListener(v -> {
                actions.statusMenu(row.task);
                return true;
            });
            Ui.icon(main, primary);
            details = Ui.label(context, "", 14);
            Ui.pad(details, 12, 8);
            details.setTextColor(Ui.SECONDARY);
            container.addView(details);
        }

        void bind(Row value) {
            row = value;
            if (row.type != 0) {
                title.setText(row.label);
                if (row.type == 1) {
                    expand.setImageResource(row.expanded ? R.drawable.ic_down : R.drawable.ic_right);
                    expand.setContentDescription(row.expanded ? "Свернуть завершённые задачи" : "Показать завершённые задачи");
                }
                return;
            }
            Card task = row.task;
            title.setText(task.title());
            title.setTypeface(null, row.urgent ? Typeface.BOLD : Typeface.NORMAL);
            title.setTextColor(row.urgent ? Ui.RED : Ui.TEXT);
            hint.setText(row.label);
            hint.setVisibility(row.label.isEmpty() ? View.GONE : View.VISIBLE);
            hint.setTextColor(row.urgent ? Ui.RED : Ui.SECONDARY);
            expand.setImageResource(row.expanded ? R.drawable.ic_down : R.drawable.ic_right);
            expand.setContentDescription(row.expanded ? "Свернуть подробности" : "Показать подробности");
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
            details.setVisibility(row.expanded ? View.VISIBLE : View.GONE);
            if (row.expanded && task.task() != null) {
                var parts = new ArrayList<String>();
                if (!task.task().details().isBlank()) parts.add(task.task().details());
                if (!task.task().motivation().isBlank()) parts.add("Зачем: " + task.task().motivation());
                if (parts.isEmpty()) parts.add("Подробностей пока нет");
                details.setText(String.join("\n\n", parts));
            }
        }
    }
}
