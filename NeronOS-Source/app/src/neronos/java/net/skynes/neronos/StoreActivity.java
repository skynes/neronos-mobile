package net.skynes.neronos;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.f2p.neron.R;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executors;

public final class StoreActivity extends Activity {
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout list;
    private TextView status;
    private String id;
    private boolean started;
    private String webPackage;
    private boolean externalAction;
    private boolean restoring;
    private Runnable afterPermission;
    private boolean permissionReturned;
    private volatile boolean active;
    private final Runnable refresh = this::showResult;

    static void open(Activity activity, String text) {
        activity.startActivity(new Intent(activity, StoreActivity.class).putExtra("command", text));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.store_title);
        var scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(18 * getResources().getDisplayMetrics().density);
        list.setPadding(pad, pad, pad, pad);
        status = new TextView(this);
        status.setText(R.string.store_searching);
        list.addView(status);
        scroll.addView(list);
        setContentView(scroll);
        if (savedInstanceState != null) {
            id = savedInstanceState.getString("operation");
            webPackage = savedInstanceState.getString("webPackage");
            restoring = true;
            started = true;
            if (id == null) status.setText(R.string.talk_cancelled);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("operation", id);
        state.putString("webPackage", webPackage);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || !active) return;
        startSearch();
    }

    private void startSearch() {
        if (permissionReturned && afterPermission != null) {
            var resume = afterPermission;
            afterPermission = null;
            permissionReturned = false;
            if (getPackageManager().canRequestPackageInstalls()) resume.run();
            else {
                StoreOperations.update(this, id, "", "cancelled");
                showResult();
            }
            return;
        }
        if (id != null) { showResult(); return; }
        if (started) return;
        started = true;
        String candidate = getIntent().getStringExtra("candidate_ref");
        if (candidate != null) {
            try { choose(StoreOperations.take(candidate)); }
            catch (IOException expired) { status.setText(R.string.store_unverified); }
            return;
        }
        String command = getIntent().getStringExtra("command");
        var query = AppSearch.Query.parse(command);
        var direct = ApkRequest.parse(command);
        if (direct != null) {
            if (direct.target() != null) choose(new AppSearch.Item("rustore", direct.target(), direct.target(),
                    AppSearch.Route.STORE, direct.target()));
            else if (direct.expected() == null) submit(null, direct);
            else choose(new AppSearch.Item("official", command, direct.expected(), AppSearch.Route.APK, direct.address()));
            return;
        }
        if (query == null) { status.setText(R.string.apk_failed); return; }
        worker.execute(() -> {
            try {
                var found = StoreOperations.CATALOG.search(query);
                runOnUiThread(() -> {
                    if (!active || !hasWindowFocus()) { status.setText(R.string.talk_cancelled); return; }
                    var exact = AppSearch.automatic(query, found);
                    if (exact != null) { choose(exact); return; }
                    String message = getString(found.items().isEmpty() ? R.string.store_empty : R.string.store_pick, query.text());
                    if (!found.unavailable().isEmpty()) message += "\n" + getString(R.string.store_unavailable, String.join(", ", found.unavailable()));
                    status.setText(message);
                    for (var item : found.items()) {
                        String label = item.route() == AppSearch.Route.WEB ? getString(R.string.store_web, item.label()) : item.label();
                        button(label, () -> choose(item));
                    }
                    if (query.source().equals("auto")) button(getString(R.string.store_all), () -> {
                        list.removeViews(1, list.getChildCount() - 1);
                        getIntent().putExtra("command", "найди " + query.text() + " во всех магазинах");
                        started = false;
                        status.setText(R.string.store_searching);
                        startSearch();
                    });
                });
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        });
    }

    private void button(String label, Runnable action) {
        var button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(view -> { if (active && hasWindowFocus() && id == null) action.run(); });
        list.addView(button);
    }

    private void choose(AppSearch.Item item) {
        if (item.requiredStore() != null && getPackageManager().getLaunchIntentForPackage(item.requiredStore()) == null
                && (item.packageName() == null || getPackageManager().getLaunchIntentForPackage(item.packageName()) == null)
                && !AgentInstaller.automatic()) {
            list.removeViews(1, list.getChildCount() - 1);
            status.setText(getString(R.string.store_dependency, item.subject(),
                    ApkRequest.GALLERY.equals(item.requiredStore()) ? "AppGallery" : "RuStore"));
            button(getString(android.R.string.ok), () -> submit(item, null));
            if (!StoreAssistant.available()) button(getString(R.string.store_assistant), () -> {
                var settings = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                if (settings.resolveActivity(getPackageManager()) != null) startActivity(settings);
            });
            button(getString(android.R.string.cancel), () -> {
                StoreOperations.update(this, getIntent().getStringExtra("request_id"), item.subject(), "cancelled");
                finish();
            });
        } else submit(item, null);
    }

    private void submit(AppSearch.Item item, ApkRequest direct) {
        list.removeViews(1, list.getChildCount() - 1);
        if (item != null && item.route() == AppSearch.Route.WEB) webPackage = item.packageName();
        if (id == null) id = getIntent().getStringExtra("request_id");
        if (id == null) id = UUID.randomUUID().toString();
        if (requiresDownload(item) && AgentInstaller.needsSourcePermission(this)) {
            afterPermission = () -> submit(item, direct);
            StoreOperations.update(this, id, item == null ? "" : item.subject(), "pending_confirmation");
            try {
                startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.fromParts("package", getPackageName(), null)), 22);
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                afterPermission = null;
                StoreOperations.update(this, id, "", "failed");
                showResult();
            }
            return;
        }
        if (ApkInstallJob.enqueue(this, item, id)) {
            showResult();
            return;
        }
        status.setText(R.string.talk_processing);
        worker.execute(() -> {
            if (direct != null) AgentInstaller.run(this, direct, null, null, () -> active, id);
            else StoreOperations.install(this, item, id, () -> active);
            runOnUiThread(this::showResult);
        });
    }

    private boolean requiresDownload(AppSearch.Item item) {
        if (item == null) return true;
        if (item.route() == AppSearch.Route.WEB && item.requiredStore() == null) return false;
        var pm = getPackageManager();
        if (item.requiredStore() != null && pm.getLaunchIntentForPackage(item.requiredStore()) != null) return false;
        if (item.packageName() == null) return true;
        try {
            pm.getPackageInfo(item.packageName(), 0);
            return false;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) { return true; }
    }

    private void showResult() {
        status.removeCallbacks(refresh);
        if (!active || id == null) return;
        try {
            var data = StoreOperations.status(this, id);
            String state = data.get("state").getAsString();
            String name = data.get("package").getAsString();
            int message = switch (state) {
                case "downloading" -> R.string.apk_background;
                case "installed" -> R.string.store_installed;
                case "already_installed" -> R.string.store_already;
                case "submitted", "pending_confirmation" -> R.string.apk_submitted;
                case "waiting_store" -> R.string.apk_card;
                case "external_search", "waiting_appgallery" -> R.string.store_external;
                case "cancelled" -> R.string.talk_cancelled;
                case "expired", "unverified" -> R.string.store_unverified;
                default -> R.string.apk_failed;
            };
            status.setText((name.isEmpty() ? "" : name + "\n") + getString(message));
            setResult(RESULT_OK, new Intent().putExtra("summary", status.getText().toString()));
            if (state.equals("external_search") && !externalAction) {
                externalAction = true;
                var pick = new Button(this);
                pick.setText(R.string.store_file);
                pick.setFilterTouchesWhenObscured(true);
                pick.setOnClickListener(view -> {
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/vnd.android.package-archive"), 21);
                    } catch (android.content.ActivityNotFoundException unavailable) { status.setText(R.string.apk_failed); }
                });
                list.addView(pick);
            }
            if (state.equals("downloading") || state.equals("waiting_store") || state.equals("waiting_appgallery") || state.equals("submitted") || state.equals("pending_confirmation")) {
                status.postDelayed(refresh, 1200);
            }
        } catch (IOException notSubmitted) {
            if (restoring) status.setText(R.string.store_unverified);
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 22) {
            permissionReturned = true;
            if (active && hasWindowFocus()) startSearch();
            return;
        }
        if (code != 21 || result != RESULT_OK || data == null || data.getData() == null) return;
        var uri = data.getData();
        if (!"content".equals(uri.getScheme())) return;
        list.removeViews(1, list.getChildCount() - 1);
        status.setText(R.string.talk_processing);
        restoring = false;
        id = UUID.randomUUID().toString();
        worker.execute(() -> {
            var check = AppPackageOperations.checkTrustedApk(this, uri);
            if (check.digest().isEmpty() || webPackage != null && !webPackage.equals(check.packageName())) {
                StoreOperations.update(this, id, "", "failed");
            } else {
                AgentInstaller.run(this, null, uri, check.digest(), () -> active, id);
            }
            runOnUiThread(this::showResult);
        });
    }

    @Override protected void onResume() {
        super.onResume();
        StoreAssistant.cancel();
        active = true;
    }
    @Override protected void onPause() {
        active = false;
        status.removeCallbacks(refresh);
        super.onPause();
    }
    @Override public void finish() {
        if (id == null && getIntent() != null && getIntent().hasExtra("request_id")) {
            StoreOperations.update(this, getIntent().getStringExtra("request_id"), getIntent().getStringExtra("target"), "cancelled");
        }
        super.finish();
    }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
