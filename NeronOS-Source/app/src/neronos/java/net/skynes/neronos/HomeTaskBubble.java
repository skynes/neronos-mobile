package net.skynes.neronos;

import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.f2p.neron.R;

import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class HomeTaskBubble {
    private final HomeActivity home;
    private final TaskRing button;
    private final ChatPalette palette;
    private final Runnable refresh = this::update;
    private final Runnable collapse = () -> hide(true);
    private List<HomeTasks.Task> shown = List.of();
    private Dialog dialog;
    private LinearLayout rows;

    HomeTaskBubble(HomeActivity home) {
        this.home = home;
        var theme = new ContextThemeWrapper(home, ChatPalette.theme(home));
        palette = new ChatPalette(theme);
        button = new TaskRing(theme, palette.accent);
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setBackground(surface(30));
        button.setElevation(dp(10));
        button.setVisibility(View.GONE);
        button.setOnClickListener(view -> open());
        var position = new FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM | Gravity.END);
        position.setMarginEnd(dp(16));
        position.bottomMargin = dp(85);
        home.<FrameLayout>findViewById(R.id.mirror_controls).addView(button, position);
    }

    private int dp(int value) { return Math.round(value * home.getResources().getDisplayMetrics().density); }

    private GradientDrawable surface(int radius) {
        var background = new GradientDrawable();
        background.setColor(palette.surface);
        background.setCornerRadius(dp(radius));
        return background;
    }

    void resume() {
        HomeTasks.observe(refresh);
        update();
    }

    void pause() {
        HomeTasks.forget(refresh);
        if (dialog != null) dialog.dismiss();
        shown = List.of();
        hide(false);
    }

    private void hide(boolean animate) {
        button.removeCallbacks(collapse);
        button.animate().cancel();
        if (!animate || !button.motion()) { button.setVisibility(View.GONE); return; }
        button.animate().scaleX(.3f).scaleY(.3f).alpha(0).setDuration(200)
                .withEndAction(() -> button.setVisibility(View.GONE)).start();
    }

    private void update() {
        var tasks = HomeTasks.active();
        boolean same = tasks.equals(shown);
        var previous = shown;
        shown = tasks;
        if (tasks.isEmpty()) {
            if (dialog != null) dialog.dismiss();
            if (previous.isEmpty()) return;
            button.setEnabled(false);
            if (!button.motion() || previous.stream().anyMatch(task -> !task.finished || task.error != 0)) {
                hide(true);
                return;
            }
            button.progress(100);
            button.setTextSize(20);
            button.setText("✓");
            button.postDelayed(collapse, 440);
            return;
        }
        if (previous.isEmpty()) {
            button.removeCallbacks(collapse);
            button.animate().cancel();
            button.setEnabled(true);
            button.setVisibility(View.VISIBLE);
            float scale = button.motion() ? .55f : 1f;
            button.setAlpha(scale);
            button.setScaleX(scale);
            button.setScaleY(scale);
            button.animate().alpha(1).scaleX(1).scaleY(1).setDuration(190).start();
        }
        int percent = HomeTasks.overall(tasks);
        button.progress(percent);
        button.setTextSize(percent < 0 ? 18 : 13);
        button.setText(percent < 0 ? Integer.toString(tasks.size()) : percent + "%");
        String label = home.getString(R.string.home_tasks_count, tasks.size());
        button.setContentDescription(percent < 0 ? label : home.getString(R.string.home_task_percent, percent, label));
        if (dialog != null) display(same);
    }

    private TextView label(int size, int color) {
        var text = new TextView(button.getContext());
        text.setTextColor(color);
        text.setTextSize(size);
        text.setMaxLines(2);
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }

    private void open() {
        update();
        if (shown.isEmpty() || dialog != null || home.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) return;
        dialog = new Dialog(home, android.R.style.Theme_Material_Dialog_NoActionBar);
        var window = dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setGravity(Gravity.BOTTOM);
        var params = window.getAttributes();
        params.y = dp(24);
        window.setAttributes(params);
        window.setDimAmount(.28f);
        var card = new LinearLayout(button.getContext());
        card.setBackground(surface(28));
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(18), dp(10), dp(12));
        var heading = label(19, palette.text);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        heading.setText(R.string.home_tasks_title);
        heading.setPadding(dp(14), 0, dp(14), dp(10));
        card.addView(heading);
        var scroll = new ScrollView(button.getContext());
        rows = new LinearLayout(button.getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        card.addView(scroll, MATCH_PARENT, WRAP_CONTENT);
        dialog.setContentView(card);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(closed -> {
            if (dialog != closed) return;
            dialog = null;
            rows = null;
            home.taskListVisible(false);
        });
        display(false);
        home.taskListVisible(true);
        dialog.show();
        window.setLayout(Math.min(dp(440), home.getWindow().getDecorView().getWidth() - dp(24)), WRAP_CONTENT);
    }

    private void display(boolean same) {
        if (!same) rows.removeAllViews();
        for (int index = 0; index < shown.size(); index++) {
            var task = shown.get(index);
            if (!same) {
                var row = new LinearLayout(button.getContext());
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(12), dp(12), dp(12));
                row.setBackgroundResource(android.R.drawable.list_selector_background);
                row.addView(new TaskRing(button.getContext(), palette.accent), dp(32), dp(32));
                var text = new LinearLayout(button.getContext());
                text.setOrientation(LinearLayout.VERTICAL);
                text.setPadding(dp(14), 0, 0, 0);
                var question = label(16, palette.text);
                question.setText(task.question.replace('\n', ' '));
                text.addView(question);
                text.addView(label(14, palette.accent));
                row.addView(text, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
                row.setOnClickListener(view -> {
                    if (dialog == null || task.finished) return;
                    dialog.dismiss();
                    HomeQuestionActivity.reopen(home, task);
                });
                rows.addView(row, MATCH_PARENT, WRAP_CONTENT);
            }
            var row = (LinearLayout) rows.getChildAt(index);
            ((TaskRing) row.getChildAt(0)).progress(task.percent);
            var text = (LinearLayout) row.getChildAt(1);
            ((TextView) text.getChildAt(1)).setText(task.status(home));
        }
    }
}
