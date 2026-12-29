package net.skynes.neronos;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Visible, confirmation-based application manager for launcher-visible packages. */
public final class AppManagerActivity extends AppCompatActivity {
    private static final int PICK_APK = 701;
    private static final int UNINSTALL = 702;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<AppCatalog.Entry> all = new ArrayList<>();
    private final List<AppCatalog.Entry> visible = new ArrayList<>();
    private final Map<String, AppUsage.Info> usage = new HashMap<>();
    private PackageAdapter adapter;
    private EditText search;
    private TextView active;
    private TextView status;
    private TextView journal;
    private String pendingUninstall;
    private int loadGeneration;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.app_manager_title);
        setContentView(buildView());
        if (state == null && getIntent().getBooleanExtra("showUpdates", false) && OwnUpdateJob.available(this)) {
            UpdateSettings.show(this);
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { filter(); }
        });
        load();
    }

    private View buildView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText(R.string.app_manager_title);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(48)));

        active = new TextView(this);
        active.setTextSize(14);
        root.addView(active, new LinearLayout.LayoutParams(-1, dp(42)));

        search = new EditText(this);
        search.setId(R.id.app_manager_search);
        search.setSingleLine(true);
        search.setHint(R.string.app_manager_search);
        root.addView(search, new LinearLayout.LayoutParams(-1, dp(52)));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button install = button(R.string.app_manager_install);
        install.setId(R.id.app_manager_install);
        install.setOnClickListener(v -> pickApk());
        Button usageAccess = button(R.string.app_manager_usage_settings);
        usageAccess.setId(R.id.app_manager_usage);
        usageAccess.setOnClickListener(v -> openUsageSettings());
        actions.addView(install, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams usageParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        usageParams.setMarginStart(dp(8));
        actions.addView(usageAccess, usageParams);
        root.addView(actions);
        var authority = button(R.string.apk_authority);
        authority.setOnClickListener(view -> {
            try {
                String system = net.skynes.neronos.bridge.BridgePolicy.SYSTEM;
                startActivity(new Intent().setClassName(system, system + ".PhoneAuthorityActivity"));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                status.setText(R.string.home_unavailable);
            }
        });
        root.addView(authority);
        if (OwnUpdateJob.available(this)) {
            var updates = button(R.string.neron_updates);
            updates.setOnClickListener(view -> UpdateSettings.show(this));
            root.addView(updates);
        }

        status = new TextView(this);
        status.setId(R.id.app_manager_status);
        status.setTextSize(13);
        status.setPadding(0, dp(8), 0, dp(8));
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        ListView list = new ListView(this);
        list.setId(R.id.app_manager_list);
        adapter = new PackageAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> launch(visible.get(position)));
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            showDetails(visible.get(position));
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        journal = new TextView(this);
        journal.setId(R.id.app_manager_journal);
        journal.setTextSize(12);
        journal.setPadding(0, dp(8), 0, 0);
        root.addView(journal, new LinearLayout.LayoutParams(-1, -2));
        renderJournal();
        return root;
    }

    @Override protected void onResume() {
        super.onResume();
        renderJournal();
        // Some Android builds return from the package confirmation without delivering a
        // useful result code. The package manager is the source of truth, so reconcile
        // the pending request whenever this screen becomes visible again.
        finalizeUninstall();
    }

    private void finalizeUninstall() {
        if (pendingUninstall == null) return;
        String packageName = pendingUninstall;
        pendingUninstall = null;
        boolean gone;
        try {
            getPackageManager().getApplicationInfo(packageName, 0);
            gone = false;
        } catch (PackageManager.NameNotFoundException missing) {
            gone = true;
        }
        AppOperationJournal.record(this, "uninstall", packageName,
                gone ? "done" : "cancelled", gone ? "confirmed" : "not removed");
        renderJournal();
        load();
    }

    private void load() {
        int token = ++loadGeneration;
        status.setText(R.string.app_manager_loading);
        worker.execute(() -> {
            List<AppCatalog.Entry> entries = AppCatalog.load(this);
            Map<String, AppUsage.Info> stats = AppUsage.today(this);
            String activePackage = AppUsage.activePackage(this);
            runOnUiThread(() -> {
                if (token != loadGeneration || isFinishing() || isDestroyed()) return;
                all.clear();
                all.addAll(entries);
                usage.clear();
                usage.putAll(stats);
                active.setText(activePackage == null
                        ? getString(R.string.app_manager_active_unknown)
                        : getString(R.string.app_manager_active, activeLabel(activePackage)));
                filter();
                status.setText(AppUsage.hasAccess(this)
                        ? getString(R.string.app_manager_count, all.size())
                        : getString(R.string.app_manager_count_no_usage, all.size()));
            });
        });
    }


    private String activeLabel(String packageName) {
        for (AppCatalog.Entry entry : all) {
            if (entry.packageName().equals(packageName)) return entry.label();
        }
        return packageName;
    }

    private void filter() {
        if (adapter == null) return;
        String query = search == null ? "" : search.getText().toString();
        visible.clear();
        for (AppCatalog.Entry entry : all) if (AppCatalog.matches(entry, query)) visible.add(entry);
        adapter.notifyDataSetChanged();
        if (visible.isEmpty() && !all.isEmpty()) status.setText(R.string.app_manager_no_matches);
    }

    private void launch(AppCatalog.Entry entry) {
        try {
            startActivity(Intent.makeMainActivity(entry.component())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            AppOperationJournal.record(this, "open", entry.packageName(), "done", "launcher");
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            AppOperationJournal.record(this, "open", entry.packageName(), "error", "not launchable");
            Toast.makeText(this, R.string.home_unavailable, Toast.LENGTH_SHORT).show();
        }
        renderJournal();
    }

    private void showDetails(AppCatalog.Entry entry) {
        AppUsage.Info info = usage.get(entry.packageName());
        String use = info == null ? getString(R.string.app_manager_usage_missing) : info.summary();
        String message = getString(R.string.app_manager_details, entry.packageName(),
                AppCatalog.originLabel(entry.origin()), use, entry.activityName());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(entry.label()).setMessage(message)
                .setPositiveButton(R.string.app_manager_open, (d, w) -> launch(entry))
                .setNeutralButton(R.string.app_manager_info, (d, w) -> openDetails(entry.packageName()))
                .setNegativeButton(android.R.string.cancel, null).create();
dialog.show();
        if (entry.origin() == AppCatalog.Origin.USER && !entry.packageName().equals(getPackageName())) {
            dialog.setButton(AlertDialog.BUTTON_NEGATIVE, getString(R.string.app_manager_uninstall),
                    (d, w) -> uninstall(entry));
        }
    }

    private void openDetails(String packageName) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + packageName)));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.home_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void uninstall(AppCatalog.Entry entry) {
        if (entry.packageName().equals(getPackageName())) {
            Toast.makeText(this, R.string.app_manager_uninstall_self, Toast.LENGTH_SHORT).show();
            return;
        }
        if (entry.origin() != AppCatalog.Origin.USER) {
            Toast.makeText(this, R.string.app_manager_uninstall_system, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.app_manager_uninstall)
                .setMessage(getString(R.string.app_manager_uninstall_confirm, entry.label(), entry.packageName()))
                .setPositiveButton(R.string.app_manager_uninstall, (d, w) -> {
                    pendingUninstall = entry.packageName();
                    AppOperationJournal.record(this, "uninstall", entry.packageName(), "requested", "system confirmation");
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_UNINSTALL_PACKAGE)
                                .setData(Uri.parse("package:" + entry.packageName()))
                                .putExtra(Intent.EXTRA_RETURN_RESULT, true), UNINSTALL);
                    } catch (ActivityNotFoundException | SecurityException unavailable) {
                        pendingUninstall = null;
                        AppOperationJournal.record(this, "uninstall", entry.packageName(), "error", "installer unavailable");
                    }
                    renderJournal();
                }).setNegativeButton(android.R.string.cancel, (d, w) ->
                        AppOperationJournal.record(this, "uninstall", entry.packageName(), "cancelled", "user cancelled"))
                .show();
    }

    private void pickApk() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", getPackageName(), null)));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(this, R.string.home_unavailable, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/vnd.android.package-archive")
                .addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(picker, PICK_APK); }
        catch (ActivityNotFoundException unavailable) { Toast.makeText(this, R.string.home_unavailable, Toast.LENGTH_SHORT).show(); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == UNINSTALL) {
            finalizeUninstall();
            return;
        }
        if (requestCode != PICK_APK) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            AppOperationJournal.record(this, "install", "", "cancelled", "file picker");
            renderJournal();
            return;
        }
        Uri uri = data.getData();
        worker.execute(() -> {
            AppPackageOperations.Check check = AppPackageOperations.checkTrustedApk(this, uri);
            if (!check.accepted() && !check.digest().isEmpty()) {
                int result = AgentInstaller.run(this, null, uri, check.digest(), () -> !isFinishing());
                runOnUiThread(() -> { status.setText(result); renderJournal(); });
                return;
            }
            runOnUiThread(() -> {
                if (!check.accepted()) {
                    AppOperationJournal.record(this, "install", check.packageName(), "rejected", check.reason());
                    status.setText(getString(R.string.app_manager_install_failed, check.reason()));
                    renderJournal();
                    return;
                }
                new AlertDialog.Builder(this).setTitle(R.string.app_manager_install)
                        .setMessage(getString(R.string.app_manager_install_confirm, check.label(), check.packageName()))
                        .setPositiveButton(R.string.app_manager_install, (d, w) -> install(uri, check))
                        .setNegativeButton(android.R.string.cancel, (d, w) -> {
                            AppOperationJournal.record(this, "install", check.packageName(), "cancelled", "user cancelled");
                            renderJournal();
                        }).show();
            });
        });
    }

    private void install(Uri uri, AppPackageOperations.Check check) {
        AppOperationJournal.record(this, "install", check.packageName(), "requested", "trusted signer");
        status.setText(R.string.app_manager_install_started);
        worker.execute(() -> {
            try {
                AppPackageOperations.install(this, uri, check);
            } catch (Exception failure) {
                String detail = failure.getMessage() == null ? "installer rejected" : failure.getMessage();
                AppOperationJournal.record(this, "install", check.packageName(), "rejected", detail);
            }
            runOnUiThread(() -> { renderJournal(); load(); });
        });
    }

    private void openUsageSettings() {
        try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
        catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.home_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void renderJournal() {
        if (journal == null) return;
        List<AppOperationJournal.Event> events = AppOperationJournal.read(this);
        if (events.isEmpty()) {
            journal.setText(R.string.app_manager_journal_empty);
            return;
        }
        StringBuilder text = new StringBuilder(getString(R.string.app_manager_journal));
        DateFormat format = DateFormat.getTimeInstance(DateFormat.SHORT);
        for (AppOperationJournal.Event event : events) {
            text.append('\n').append(format.format(new Date(event.time()))).append(" · ").append(event.line());
        }
        journal.setText(text);
    }

    private Button button(int label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onDestroy() {
        loadGeneration++;
        worker.shutdownNow();
        super.onDestroy();
    }

    private final class PackageAdapter extends ArrayAdapter<AppCatalog.Entry> {
        PackageAdapter() { super(AppManagerActivity.this, android.R.layout.simple_list_item_1, visible); }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            AppCatalog.Entry entry = getItem(position);
            LinearLayout row = recycled instanceof LinearLayout ? (LinearLayout) recycled : new LinearLayout(AppManagerActivity.this);
            row.removeAllViews();
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(4), dp(8), dp(4), dp(8));
            LinearLayout line = new LinearLayout(AppManagerActivity.this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            ImageView icon = new ImageView(AppManagerActivity.this);
            Drawable drawable = null;
            try { drawable = getPackageManager().getApplicationIcon(entry.packageName()); } catch (PackageManager.NameNotFoundException ignored) {}
            if (drawable != null) icon.setImageDrawable(drawable);
            line.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
            TextView title = new TextView(AppManagerActivity.this);
            title.setText(entry.displayLabel());
            title.setTextSize(16);
            title.setPadding(dp(8), 0, 0, 0);
            line.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            Button info = button(R.string.app_manager_info);
            info.setOnClickListener(v -> showDetails(entry));
            line.addView(info, new LinearLayout.LayoutParams(-2, dp(44)));
            row.addView(line);
            TextView metadata = new TextView(AppManagerActivity.this);
            AppUsage.Info stat = usage.get(entry.packageName());
            metadata.setText(getString(R.string.app_manager_origin, AppCatalog.originLabel(entry.origin()),
                    stat == null ? getString(R.string.app_manager_usage_missing) : stat.summary()));
            metadata.setPadding(dp(52), 0, 0, 0);
            row.addView(metadata);
            return row;
        }
    }
}
