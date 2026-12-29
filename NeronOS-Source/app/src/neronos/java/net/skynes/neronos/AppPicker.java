package net.skynes.neronos;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;

import com.f2p.neron.R;
import com.f2p.neron.classes.capabilities.ApprovalStore;
import com.f2p.neron.classes.capabilities.PolicyEngine.Operation;
import com.f2p.neron.classes.capabilities.PolicyEngine.Source;
import com.f2p.neron.classes.capabilities.PolicyEngine.Step;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Both Home and the local command open this picker. Only a tap selects a component. */
final class AppPicker implements AutoCloseable {
    private record Choice(ResolveInfo app, String label, Step step) {
        String key() { return new ComponentName(step.target(), step.arguments()).flattenToString(); }
    }

    private final AppCompatActivity host;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private int generation;
    private boolean loading;

    AppPicker(AppCompatActivity host) { this.host = host; }

    void open(Consumer<Boolean> onShown) {
        open(new LocalTurn(LocalTurn.newScope(host), Source.BUTTON, UUID.randomUUID()), null, onShown);
    }

    void open(LocalTurn turn, String name, Consumer<Boolean> onShown) {
        if (loading || dialog != null) {
            onShown.accept(false);
            return;
        }
        loading = true;
        int token = ++generation;
        PackageManager pm = host.getPackageManager();
        worker.execute(() -> {
            List<ResolveInfo> entries = new ArrayList<>();
            try {
                Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                entries.addAll(pm.queryIntentActivities(query, 0));
                entries.removeIf(r -> !r.activityInfo.exported || host.getPackageName().equals(r.activityInfo.packageName));
                if (name != null) entries.removeIf(r -> !LocalRequest.matches(name, r.loadLabel(pm).toString()));
                entries.sort(new ResolveInfo.DisplayNameComparator(pm));
            } catch (RuntimeException unavailable) {
                entries.clear();
            }
            host.runOnUiThread(() -> {
                if (generation != token) return;
                loading = false;
                if (!host.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) return;
                if (entries.isEmpty() || !host.hasWindowFocus()) {
                    onShown.accept(false);
                    return;
                }
                show(turn, pm, entries);
                onShown.accept(true);
            });
        });
    }

    private void show(LocalTurn turn, PackageManager pm, List<ResolveInfo> entries) {
        UUID call = UUID.randomUUID();
        ApprovalStore approval = new ApprovalStore(SystemClock::elapsedRealtime);
        List<Choice> choices = new ArrayList<>();
        for (var entry : entries) {
            String label = entry.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
            Step step = turn.step(2, call, Operation.LAUNCH_APP, entry.activityInfo.packageName, entry.activityInfo.name);
            choices.add(new Choice(entry, label, step));
        }
        boolean home = host instanceof HomeActivity;
        var preferences = host.getPreferences(AppCompatActivity.MODE_PRIVATE);
        Set<String> pins = new HashSet<>(preferences.getStringSet("pinned_apps", Set.of()));
        int size = Math.round(32 * host.getResources().getDisplayMetrics().density);
        ArrayAdapter<Choice> rows = new ArrayAdapter<>(host, android.R.layout.simple_list_item_1, new ArrayList<>(choices)) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, recycled, parent);
                Choice choice = getItem(position);
                ResolveInfo entry = choice.app();
                row.setSingleLine(false);
                String label = home && pins.contains(choice.key())
                        ? host.getString(R.string.home_pinned, choice.label()) : choice.label();
                row.setText(host.getString(R.string.action_app_row, label, entry.activityInfo.packageName));
                Drawable icon = entry.loadIcon(pm);
                icon.setBounds(0, 0, size, size);
                row.setCompoundDrawablesRelative(icon, null, null, null);
                row.setCompoundDrawablePadding(size / 2);
                return row;
            }
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle(R.string.action_open_app);
        EditText search = new EditText(host);
        TextView hint = new TextView(host);
        Runnable refresh = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            rows.setNotifyOnChange(false);
            rows.clear();
            choices.stream().filter(choice -> choice.label().toLowerCase(Locale.ROOT).contains(query)
                            || choice.step().target().toLowerCase(Locale.ROOT).contains(query))
                    .sorted(Comparator.comparing(choice -> !pins.contains(choice.key())))
                    .forEach(rows::add);
            rows.notifyDataSetChanged();
            hint.setText(rows.isEmpty() ? R.string.home_no_matches : R.string.home_favorite_hint);
        };
        if (home) {
            LinearLayout header = new LinearLayout(host);
            header.setOrientation(LinearLayout.VERTICAL);
            header.setPadding(size / 2, size / 2, size / 2, size / 4);
            search.setHint(R.string.home_search);
            search.setId(R.id.home_filter);
            search.setSingleLine(true);
            search.setSaveEnabled(false);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) { refresh.run(); }
            });
            header.addView(search);
            header.addView(hint);
            builder.setCustomTitle(header);
            refresh.run();
        }
        dialog = builder
                .setAdapter(rows, (d, index) -> {
                    if (dialog != d || !dialog.isShowing() || host.isFinishing() || index < 0 || index >= rows.getCount()) return;
                    Step selected = rows.getItem(index).step();
                    if (!approval.consume(selected)) {
                        Toast.makeText(host, R.string.local_expired, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        host.startActivity(Intent.makeMainActivity(new ComponentName(selected.target(),
                                selected.arguments())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                    } catch (ActivityNotFoundException | SecurityException unavailable) {
                        Toast.makeText(host, R.string.home_unavailable, Toast.LENGTH_SHORT).show();
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
        approval.present(choices.stream().map(Choice::step).collect(java.util.stream.Collectors.toList()));
        if (home) dialog.getListView().setOnItemLongClickListener((parent, view, index, id) -> {
            String key = rows.getItem(index).key();
            if (!pins.add(key)) pins.remove(key);
            preferences.edit().putStringSet("pinned_apps", new HashSet<>(pins)).apply();
            refresh.run();
            return true;
        });
        dialog.setOnDismissListener(d -> {
            approval.revoke();
            if (dialog == d) dialog = null;
        });
    }

    boolean showing() { return dialog != null && dialog.isShowing(); }

    void dismiss() {
        generation++;
        loading = false;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    @Override public void close() {
        dismiss();
        worker.shutdownNow();
    }
}
