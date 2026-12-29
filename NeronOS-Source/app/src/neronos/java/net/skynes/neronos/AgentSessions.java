package net.skynes.neronos;

import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import com.f2p.neron.R;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Executors;

final class AgentSessions implements View.OnClickListener {
    private static final java.util.concurrent.Executor IO = Executors.newSingleThreadExecutor();
    private final HistoryActivity activity;
    private final DateFormat time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);

    AgentSessions(HistoryActivity activity) { this.activity = activity; }

    @Override public void onClick(View button) { load(button, false); }

    private void load(View button, boolean clear) {
        button.setEnabled(false);
        IO.execute(() -> {
            boolean saved = !clear || McpJournal.clear(activity);
            var traces = McpJournal.sessions(activity);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                button.setEnabled(true);
                if (!saved) Toast.makeText(activity, R.string.mcp_clear_failed, Toast.LENGTH_LONG).show();
                show(button, traces);
            });
        });
    }

    private ArrayAdapter<String> rows(List<String> labels) {
        return new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                var label = (TextView) super.getView(position, recycled, parent);
                label.setSingleLine(false);
                int padding = Math.round(14 * activity.getResources().getDisplayMetrics().density);
                label.setPadding(padding, padding, padding, padding);
                label.setTextSize(15);
                return label;
            }
        };
    }

    private void show(View button, List<McpJournal.Trace> traces) {
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.mcp_sessions)
                .setNegativeButton(R.string.local_back, null)
                .setPositiveButton(R.string.mcp_reload, (owner, which) -> load(button, false))
                .setNeutralButton(R.string.mcp_clear, (owner, which) -> new AlertDialog.Builder(activity)
                        .setMessage(R.string.mcp_clear_message).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.mcp_clear, (confirmation, option) -> load(button, true)).show());
        if (traces.isEmpty()) dialog.setMessage(R.string.mcp_sessions_empty);
        else {
            var labels = new ArrayList<String>();
            for (var trace : traces) {
                var first = trace.steps().get(0);
                String chat = trace.chat();
                long failures = trace.steps().stream().filter(McpJournal.Step::failed).count();
                labels.add(time.format(new Date(first.time())) + " · " + first.source() + "\n"
                        + (first.backend() ? activity.getString(R.string.mcp_backend_session, trace.id().substring(0, 8)) + "\n" : "")
                        + (chat != null ? activity.getString(R.string.mcp_chat_tag, chat) + "\n"
                                : first.caller() == null ? "" : first.caller() + " · ")
                        + first.tool() + (trace.steps().size() > 1 ? " → …" : "") + "\n"
                        + activity.getString(R.string.mcp_session_stats, trace.steps().size(), failures, trace.span())
                        + (trace.partial() ? "\n" + activity.getString(R.string.mcp_partial) : ""));
            }
            dialog.setSingleChoiceItems(rows(labels), -1, (owner, index) -> details(traces.get(index)));
        }
        secureShow(dialog);
    }

    private void details(McpJournal.Trace trace) {
        var labels = new ArrayList<String>();
        for (var step : trace.steps()) {
            String result = step.status() == null ? activity.getString(R.string.mcp_unfinished)
                    : activity.getString(R.string.mcp_step_result, step.status(), step.duration());
            labels.add("#" + step.number() + "  " + step.tool() + " · " + step.source() + "\n"
                    + activity.getString(R.string.mcp_step_offset, time.format(new Date(step.time())), step.offset())
                    + "\n" + (step.failed() ? "⚠ " : "") + result);
        }
        secureShow(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.mcp_sessions)
                + " · " + trace.id().substring(0, 8)).setAdapter(rows(labels), null).setNegativeButton(R.string.local_back, null));
    }

    private void secureShow(AlertDialog.Builder builder) {
        var dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
}
