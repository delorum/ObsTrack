package ru.obstrack.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

final class Ui {
    static final int BACKGROUND = Color.rgb(30, 35, 42);
    static final int SURFACE = Color.rgb(40, 46, 56);
    static final int TEXT = Color.rgb(230, 231, 236);
    static final int SECONDARY = Color.rgb(160, 171, 189);
    static final int ACCENT = Color.rgb(181, 163, 232);
    static final int SOLVED = 0xffa7cd65;
    static final int RED = Color.rgb(255, 138, 148);
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    record Field(TextInputLayout layout, TextInputEditText input) {
        String text() { return input.getText() == null ? "" : input.getText().toString(); }
    }

    private Ui() {}

    static int dp(Context context, int value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }

    static LinearLayout column(Context context) {
        var view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    static LinearLayout row(Context context) {
        var view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    static void add(LinearLayout row, View view, int width, int height, float weight) {
        var params = new LinearLayout.LayoutParams(width, height, weight);
        if (row.getChildCount() > 0) params.setMarginStart(dp(row.getContext(), 8));
        row.addView(view, params);
    }

    static void pad(View view, int horizontal, int vertical) {
        var context = view.getContext();
        view.setPadding(dp(context, horizontal), dp(context, vertical), dp(context, horizontal), dp(context, vertical));
    }

    static TextView label(Context context, String value, int size) {
        var view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(TEXT);
        return view;
    }

    static TextView action(Context context, String value, Runnable click) {
        var view = label(context, value, 15);
        view.setTextColor(ACCENT);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setMinHeight(dp(context, 48));
        pad(view, 8, 0);
        selectable(view);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    static ImageButton icon(Context context, int drawable, String description, Runnable click) {
        var view = new ImageButton(context);
        view.setImageResource(drawable);
        view.setImageTintList(ColorStateList.valueOf(ACCENT));
        view.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        view.setPadding(0, 0, 0, 0);
        view.setContentDescription(description);
        selectable(view);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    static void icon(LinearLayout row, ImageButton button) {
        int size = dp(row.getContext(), 48);
        add(row, button, size, size, 0);
    }

    static void selectable(View view) {
        var value = new TypedValue();
        view.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        view.setBackgroundResource(value.resourceId);
    }

    static Field field(Context context, String hint, String initial, boolean multiple) {
        var frame = new TextInputLayout(context);
        frame.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        frame.setHint(hint);
        var input = new TextInputEditText(frame.getContext());
        input.setSingleLine(!multiple);
        int inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
        if (multiple) {
            inputType |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
            input.setMinLines(2);
        }
        input.setInputType(inputType);
        input.setTextColor(TEXT);
        frame.addView(input, new LinearLayout.LayoutParams(MATCH, WRAP));
        pad(input, 12, 12);
        input.setText(initial);
        return new Field(frame, input);
    }

    static GradientDrawable surface() {
        var shape = new GradientDrawable();
        shape.setColor(SURFACE);
        shape.setCornerRadius(12);
        return shape;
    }
}
