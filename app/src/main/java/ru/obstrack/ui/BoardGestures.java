package ru.obstrack.ui;

import android.graphics.Canvas;
import android.view.HapticFeedbackConstants;

import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

import ru.obstrack.core.Board.Card;
import ru.obstrack.core.Task;

final class BoardGestures extends ItemTouchHelper.SimpleCallback {
    interface Actions {
        boolean enabled();
        boolean backlog();
        boolean canDrag();
        boolean sameGroup(Card first, Card second);
        void move(Card task, Card target);
        void swiped(Card task);
    }

    private final BoardRows rows;
    private final Actions actions;
    private Card dragged;
    private int origin;
    private int finalPosition;
    private List<Card> initialOrder;

    BoardGestures(BoardRows rows, Actions actions) {
        super(0, 0);
        this.rows = rows;
        this.actions = actions;
    }

    @Override public boolean isLongPressDragEnabled() { return false; }

    @Override public float getSwipeThreshold(RecyclerView.ViewHolder holder) {
        if (holder.itemView.getParent() instanceof RecyclerView list && list.getWidth() > 0)
            return (float) Ui.dp(list.getContext(), 64) / list.getWidth();
        return super.getSwipeThreshold(holder);
    }

    @Override public float getSwipeEscapeVelocity(float defaultValue) {
        return Float.POSITIVE_INFINITY;
    }

    @Override public long getAnimationDuration(RecyclerView recycler, int type, float dx, float dy) {
        return type == ItemTouchHelper.ANIMATION_TYPE_DRAG ? super.getAnimationDuration(recycler, type, dx, dy) : 0;
    }

    @Override public void onChildDraw(Canvas canvas, RecyclerView recycler, RecyclerView.ViewHolder holder,
                                      float dx, float dy, int state, boolean active) {
        if (state == ItemTouchHelper.ACTION_STATE_SWIPE) {
            int limit = Ui.dp(recycler.getContext(), 12);
            dx = active ? Math.max(-limit, Math.min(dx, limit)) : 0;
        }
        super.onChildDraw(canvas, recycler, holder, dx, dy, state, active);
    }

    @Override public int getMovementFlags(RecyclerView recycler, RecyclerView.ViewHolder holder) {
        Card task = rows.taskAt(holder.getAdapterPosition());
        if (!actions.enabled() || task == null || task.status() != Task.Status.OPEN) return 0;
        int drag = actions.canDrag() ? ItemTouchHelper.UP | ItemTouchHelper.DOWN : 0;
        int swipe = actions.backlog() ? ItemTouchHelper.RIGHT : ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT;
        return makeMovementFlags(drag, swipe);
    }

    @Override public boolean onMove(RecyclerView recycler, RecyclerView.ViewHolder from, RecyclerView.ViewHolder to) {
        int source = from.getAdapterPosition();
        int destination = to.getAdapterPosition();
        Card first = rows.taskAt(source);
        Card second = rows.taskAt(destination);
        if (first == null || second == null || second.status() != Task.Status.OPEN
                || !actions.sameGroup(first, second)) return false;
        if (dragged == null) {
            dragged = first;
            origin = source;
            initialOrder = rows.taskOrder();
        }
        finalPosition = destination;
        // The extra page may arrive during drag auto-scroll. Keep original positions for the new rows.
        if (destination >= initialOrder.size()) {
            var extended = new java.util.ArrayList<>(initialOrder);
            extended.addAll(rows.taskOrder().subList(initialOrder.size(), rows.getItemCount()));
            initialOrder = extended;
        }
        rows.move(source, destination);
        return true;
    }

    @Override public void clearView(RecyclerView recycler, RecyclerView.ViewHolder holder) {
        super.clearView(recycler, holder);
        Card task = dragged;
        dragged = null;
        if (task != null && actions.enabled() && finalPosition != origin)
            actions.move(task, initialOrder.get(finalPosition));
        initialOrder = null;
    }

    @Override public void onSwiped(RecyclerView.ViewHolder holder, int direction) {
        int position = holder.getAdapterPosition();
        Card task = rows.taskAt(position);
        getDefaultUIUtil().clearView(holder.itemView);
        if (position != RecyclerView.NO_POSITION) rows.notifyItemChanged(position);
        if (task != null && actions.enabled()) {
            holder.itemView.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            actions.swiped(task);
        }
    }
}
