package ru.medprotocol.probe;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

final class ScreenUi {
    enum Action { PRIMARY, SECONDARY, QUIET, DANGER }

    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int[] DISABLED = {-android.R.attr.state_enabled};
    private static final int[] FOCUSED = {android.R.attr.state_focused};
    private static final int[] CHECKED = {android.R.attr.state_checked};
    private static final int[] DEFAULT = {};
    private final Activity activity;
    private ScrollView scroll;
    private boolean guided;

    ScreenUi(Activity activity) {
        this.activity = activity;
    }

    int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    int color(int id) {
        return activity.getColor(id);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout page() { return page(null); }

    LinearLayout page(LinearLayout footer) {
        return page(null, footer);
    }

    LinearLayout guidedPage(LinearLayout header, LinearLayout footer) {
        return page(header, footer);
    }

    private LinearLayout page(LinearLayout header, LinearLayout footer) {
        guided = header != null;
        scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.ui_canvas));
        LinearLayout guidedBody = header == null ? null : column();
        LinearLayout container = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = Math.min(MeasureSpec.getSize(widthSpec), dp(640));
                int gutter = dp(width >= dp(520) ? 32 : 20);
                View content = guidedBody == null ? this : guidedBody;
                if (content.getPaddingLeft() != gutter) {
                    content.setPadding(gutter, dp(header == null ? 12 : 20), gutter, dp(28));
                    if (header != null) header.setPadding(gutter, dp(16), gutter, dp(20));
                }
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
            }
        };
        container.setOrientation(LinearLayout.VERTICAL);
        container.setFocusableInTouchMode(true);
        if (header != null) {
            container.setBackgroundColor(color(R.color.ui_surface));
            header.setBackgroundColor(color(R.color.ui_step_header));
            add(container, header, 0);
            add(container, guidedBody, 0);
        }
        scroll.addView(container, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        View root = scroll;
        if (footer != null) {
            LinearLayout frame = column();
            frame.setBackgroundColor(color(guided ? R.color.ui_surface : R.color.ui_canvas));
            frame.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
            frame.addView(footer, new LinearLayout.LayoutParams(MATCH, WRAP));
            root = frame;
        }
        activity.setContentView(root);
        container.requestFocus();
        applyInsets(root);
        return guidedBody == null ? container : guidedBody;
    }

    @SuppressWarnings("deprecation")
    private void applyInsets(View root) {
        Window window = activity.getWindow();
        boolean night = (activity.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 29) window.getDecorView().setForceDarkAllowed(false);
        if (Build.VERSION.SDK_INT < 30) {
            View decor = window.getDecorView();
            int flag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            int appearance = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(night ? appearance & ~flag : appearance | flag);
            return;
        }
        window.setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT < 35) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
        WindowInsetsController controller = window.getInsetsController();
        if (controller != null) {
            int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(night ? 0 : bars, bars);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
    }

    void scrollTo(View view) {
        ScrollView target = scroll;
        target.post(() -> {
            if (!view.isAttachedToWindow()) return;
            Rect bounds = new Rect();
            view.getDrawingRect(bounds);
            target.offsetDescendantRectToMyCoords(view, bounds);
            target.scrollTo(0, bounds.top - target.getPaddingTop() - dp(12));
        });
    }

    void scrollToTop() { scroll.scrollTo(0, 0); }

    void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(gap);
        parent.addView(child, params);
    }

    void back(LinearLayout parent, Runnable onBack) {
        Button back = button(parent, activity.getString(R.string.ui_back), R.drawable.ui_back, Action.QUIET, 0);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) back.getLayoutParams();
        params.width = WRAP;
        back.setLayoutParams(params);
        back.setOnClickListener(v -> onBack.run());
    }

    void brand(LinearLayout parent, String label) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(activity);
        mark.setImageDrawable(icon(R.drawable.ui_clipboard, color(R.color.ui_on_primary)));
        mark.setBackground(shape(color(R.color.ui_primary), 10, Color.TRANSPARENT, 0));
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(dp(36), dp(36));
        markParams.setMarginEnd(dp(10));
        row.addView(mark, markParams);
        TextView name = makeText(label, 15, true, R.color.ui_primary);
        row.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
        add(parent, row, 0);
    }

    LinearLayout card(LinearLayout parent, int gap) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(shape(color(R.color.ui_surface), 20, color(R.color.ui_border), 1));
        add(parent, card, gap);
        return card;
    }

    TextView heading(LinearLayout parent, String label, int size, int gap) {
        return heading(parent, label, size, R.color.ui_ink, gap);
    }

    TextView heading(LinearLayout parent, String label, int size, int tone, int gap) {
        TextView view = text(parent, label, size, true, tone, gap);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    void stepProgress(LinearLayout header, int step, int count) {
        LinearLayout track = new LinearLayout(activity);
        track.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < count; i++) {
            View mark = new View(activity);
            mark.setBackgroundColor(color(i <= step ? R.color.ui_step_text : R.color.ui_step_track));
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(0, dp(3), 1);
            if (i > 0) space.setMarginStart(dp(4));
            track.addView(mark, space);
        }
        add(header, track, 8);
    }

    void audioHeader(LinearLayout header, int title, int step) {
        header.removeAllViews();
        text(header, activity.getString(step == 0 ? R.string.app_name : R.string.audio_workflow),
            14, true, R.color.ui_step_muted, 0);
        heading(header, activity.getString(title), 28, R.color.ui_step_text, 6);
        if (step > 0) {
            text(header, activity.getString(R.string.audio_step, step), 14, true, R.color.ui_step_muted, 8);
            stepProgress(header, step - 1, 3);
        }
    }

    Button choice(LinearLayout parent, int titleId, int descriptionId, Runnable onClick) {
        String title = activity.getString(titleId);
        String description = activity.getString(descriptionId);
        Button choice = button(parent, title, 0, Action.QUIET, 0);
        SpannableString label = new SpannableString(title + "\n" + description);
        label.setSpan(new RelativeSizeSpan(.875f), title.length() + 1, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        choice.setText(label);
        choice.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
            icon(R.drawable.ui_arrow, color(R.color.ui_primary)), null);
        choice.setOnClickListener(v -> onClick.run());
        return choice;
    }

    void divider(LinearLayout parent) {
        View rule = new View(activity);
        rule.setBackgroundColor(color(R.color.ui_border));
        parent.addView(rule, new LinearLayout.LayoutParams(MATCH, dp(1)));
    }

    TextView text(LinearLayout parent, String label, int size, boolean bold, int tone, int gap) {
        TextView view = makeText(label, size, bold, tone);
        add(parent, view, gap);
        return view;
    }

    private TextView makeText(String label, int size, boolean bold, int tone) {
        TextView view = new TextView(activity);
        typography(view, size, bold);
        view.setTextColor(color(tone));
        view.setText(label);
        return view;
    }

    private void typography(TextView view, int size, boolean bold) {
        view.setTextSize(size);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        view.setLineSpacing(0, size >= 26 ? 1.13f : 1.25f);
    }

    void badge(TextView view, int icon, int tone, int fill) {
        view.setTextColor(color(tone));
        view.setBackground(shape(color(fill), 12, Color.TRANSPARENT, 0));
        view.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        view.setCompoundDrawablePadding(dp(8));
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon == 0 ? null : icon(icon, color(tone)), null, null, null);
    }

    Button button(LinearLayout parent, String label, int icon, Action role, int gap) {
        Button view = new Button(activity);
        view.setText(label);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setMinWidth(dp(48));
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        view.setCompoundDrawablePadding(dp(8));
        view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        typography(view, 16, true);
        view.setLetterSpacing(0);
        styleButton(view, icon, role);
        add(parent, view, gap);
        return view;
    }

    void styleButton(Button view, int icon, Action role) {
        int fill = color(R.color.ui_surface);
        int text = color(R.color.ui_primary);
        int border = color(R.color.ui_outline);
        switch (role) {
            case PRIMARY:
                fill = text;
                text = color(R.color.ui_on_primary);
                border = fill;
                break;
            case DANGER:
                fill = color(R.color.ui_danger);
                text = color(R.color.ui_on_danger);
                border = fill;
                break;
            case QUIET:
                fill = guided ? Color.TRANSPARENT : color(R.color.ui_soft);
                border = fill;
                break;
            case SECONDARY:
                break;
        }
        int disabledText = color(R.color.ui_muted);
        int disabledFill = color(R.color.ui_soft);
        int focusFill = color(R.color.ui_surface);
        int radius = guided ? 6 : 12;
        StateListDrawable states = new StateListDrawable();
        states.addState(DISABLED, shape(disabledFill, radius, disabledFill, 1));
        states.addState(FOCUSED, shape(focusFill, radius, color(R.color.ui_focus), 3));
        states.addState(DEFAULT, shape(fill, radius, border, 1));
        int focusText = color(R.color.ui_primary);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(withAlpha(text, 52)), states, null));
        ColorStateList foreground = new ColorStateList(new int[][] {DISABLED, FOCUSED, DEFAULT},
            new int[] {disabledText, focusText, text});
        view.setTextColor(foreground);
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon == 0 ? null : icon(icon, text), null, null, null);
        view.setCompoundDrawableTintList(foreground);
    }

    void styleChoice(RadioButton button) {
        int ink = color(R.color.ui_ink);
        int muted = color(R.color.ui_muted);
        int primary = color(R.color.ui_primary);
        StateListDrawable states = new StateListDrawable();
        states.addState(DISABLED, shape(color(R.color.ui_soft), 6, color(R.color.ui_border), 1));
        states.addState(FOCUSED, shape(color(R.color.ui_soft), 6, color(R.color.ui_focus), 3));
        states.addState(CHECKED, shape(color(R.color.ui_soft), 6, primary, 2));
        states.addState(DEFAULT, shape(color(R.color.ui_surface), 6, color(R.color.ui_outline), 1));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(withAlpha(primary, 40)), states, null));
        button.setButtonTintList(new ColorStateList(new int[][] {DISABLED, CHECKED, DEFAULT},
            new int[] {muted, primary, muted}));
        button.setTextColor(new ColorStateList(new int[][] {DISABLED, CHECKED, DEFAULT},
            new int[] {muted, primary, ink}));
        button.setPaddingRelative(dp(6), dp(4), dp(5), dp(4));
    }

    Button disclosure(LinearLayout parent, String label, String expandedLabel, LinearLayout panel, int gap) {
        return disclosure(parent, label, expandedLabel, panel, gap, false);
    }

    Button disclosure(LinearLayout parent, String label, String expandedLabel, LinearLayout panel, int gap, boolean expandedInitially) {
        Button toggle = button(parent, label, expandedInitially ? R.drawable.ui_chevron_up : R.drawable.ui_chevron,
            Action.SECONDARY, gap);
        panel.setVisibility(expandedInitially ? View.VISIBLE : View.GONE);
        add(parent, panel, 0);
        setDisclosureState(toggle, expandedInitially ? expandedLabel : label, expandedInitially);
        toggle.setOnClickListener(view -> {
            boolean expanded = panel.getVisibility() != View.VISIBLE;
            panel.setVisibility(expanded ? View.VISIBLE : View.GONE);
            styleButton(toggle, expanded ? R.drawable.ui_chevron_up : R.drawable.ui_chevron, Action.SECONDARY);
            setDisclosureState(toggle, expanded ? expandedLabel : label, expanded);
        });
        return toggle;
    }

    private void setDisclosureState(Button button, String label, boolean expanded) {
        button.setText(label);
        String state = activity.getString(expanded ? R.string.ui_expanded : R.string.ui_collapsed);
        if (Build.VERSION.SDK_INT >= 30) button.setStateDescription(state);
        else button.setContentDescription(label + ". " + state);
    }

    EditText editor(int lines) {
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setMinHeight(dp(48));
        if (lines > 1) input.setMinLines(lines);
        typography(input, 16, false);
        input.setTextColor(color(R.color.ui_ink));
        input.setHintTextColor(color(R.color.ui_muted));
        input.setBackgroundTintList(null);
        StateListDrawable border = new StateListDrawable();
        int fill = color(guided ? R.color.ui_surface : R.color.ui_canvas);
        int radius = guided ? 6 : 12;
        border.addState(DISABLED, shape(color(R.color.ui_soft), radius, color(R.color.ui_border), 1));
        border.addState(FOCUSED, shape(fill, radius, color(R.color.ui_focus), 2));
        border.addState(DEFAULT, shape(fill, radius, color(R.color.ui_outline), 1));
        input.setBackground(border);
        input.setPaddingRelative(dp(12), dp(12), dp(12), dp(12));
        return input;
    }

    ProgressBar progress(LinearLayout parent, boolean indeterminate, int gap) {
        ProgressBar progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(indeterminate);
        progress.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.ui_focus)));
        progress.setProgressTintList(ColorStateList.valueOf(color(R.color.ui_positive)));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(color(R.color.ui_soft)));
        progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        add(parent, progress, gap);
        if (indeterminate) progress.setVisibility(View.GONE);
        return progress;
    }

    private Drawable icon(int id, int tint) {
        Drawable icon = activity.getDrawable(id).mutate();
        icon.setTint(tint);
        return icon;
    }

    private GradientDrawable shape(int color, int radius, int border, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (stroke > 0) shape.setStroke(dp(stroke), border);
        return shape;
    }

    private int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }
}
