package net.skynes.neronos;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

/** Small owner-facing screen for resolving interrupted background actions. */
public final class BackgroundRecoveryActivity extends AppCompatActivity {
    private LinearLayout list;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.background_recovery_title);
        setContentView(buildView());
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (list != null) render();
    }

    private View buildView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = new TextView(this);
        title.setText(R.string.background_recovery_title);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(52)));
        TextView info = new TextView(this);
        info.setText(R.string.background_recovery_info);
        info.setPadding(0, 0, 0, dp(12));
        root.addView(info, new LinearLayout.LayoutParams(-1, -2));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        Button close = new Button(this);
        close.setText(android.R.string.ok);
        close.setOnClickListener(v -> finish());
        root.addView(close, new LinearLayout.LayoutParams(-1, dp(48)));
        return root;
    }

    private void render() {
        list.removeAllViews();
        String requested = getIntent().getStringExtra("id");
        boolean any = false;
        for (String id : TaskPlanCheckpointStore.activeIds(this)) {
            if (requested != null && !requested.equals(id)) continue;
            TaskPlan plan = TaskPlanCheckpointStore.load(this, id);
            if (plan == null || plan.current() == null) continue;
            any = true;
            TextView item = new TextView(this);
            item.setText(getString(R.string.background_recovery_item,
                    id, plan.current().command().name(), plan.current().state().name()));
            item.setTextSize(16);
            item.setPadding(0, dp(12), 0, dp(8));
            list.addView(item, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            addAction(actions, R.string.background_retry, id, BackgroundRuleExecutor.Resolution.RETRY);
            addAction(actions, R.string.background_mark_done, id, BackgroundRuleExecutor.Resolution.COMPLETE);
            addAction(actions, R.string.background_cancel, id, BackgroundRuleExecutor.Resolution.CANCEL);
            list.addView(actions, new LinearLayout.LayoutParams(-1, dp(52)));
        }
        if (!any) {
            TextView empty = new TextView(this);
            empty.setText(R.string.background_recovery_empty);
            empty.setTextSize(16);
            list.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void addAction(LinearLayout row, int label, String id, BackgroundRuleExecutor.Resolution resolution) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> {
            BackgroundRuleExecutor.resolve(this, id, resolution);
            render();
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
        params.setMarginEnd(dp(6));
        row.addView(button, params);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
