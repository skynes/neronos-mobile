package net.skynes.neronos;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import com.f2p.neron.R;

public final class PwaActivity extends Activity {
    private WebView web;
    private String id;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (!id.equals(key)) return;
        var entry = PwaApps.find(this, id);
        if (entry == null) {
            closeWeb();
            finishAndRemoveTask();
        } else setTitle(entry.name());
    };

    static void deleteProfile(Context context, String profile) {
        context.getMainExecutor().execute(() -> {
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
                    ProfileStore.getInstance().deleteProfile(profile);
            } catch (IllegalStateException | UnsupportedOperationException busy) {
                context.getSharedPreferences("pwa_cleanup", MODE_PRIVATE).edit().putBoolean(profile, true).apply();
            }
        });
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri data = getIntent().getData();
        id = data == null ? null : data.getSchemeSpecificPart();
        var entry = PwaApps.find(this, id);
        if (entry == null) { finishAndRemoveTask(); return; }
        PwaApps.store(this).registerOnSharedPreferenceChangeListener(changes);
        setTitle(entry.name());
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) throw new UnsupportedOperationException();
            var cleanup = getSharedPreferences("pwa_cleanup", MODE_PRIVATE);
            for (String profile : cleanup.getAll().keySet()) {
                cleanup.edit().remove(profile).apply();
                deleteProfile(this, profile);
            }
            web = new WebView(this);
            WebViewCompat.setProfile(web, entry.key());
        } catch (RuntimeException unavailable) {
            Toast.makeText(this, R.string.pwa_unavailable, Toast.LENGTH_LONG).show();
            finishAndRemoveTask();
            return;
        }
        var settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        String host = entry.url().getHost();
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !sameOrigin(host, request.getUrl());
            }

            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (!sameOrigin(host, Uri.parse(url))) {
                    view.stopLoading();
                    finishAndRemoveTask();
                }
            }
        });
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        var origin = new TextView(this);
        origin.setGravity(Gravity.CENTER);
        origin.setText(host);
        layout.addView(origin, -1, -2);
        layout.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, () -> {
            if (web != null && web.canGoBack()) web.goBack(); else finishAndRemoveTask();
        });
        web.loadUrl(entry.url().toASCIIString());
    }

    static boolean sameOrigin(String host, Uri target) {
        return "https".equalsIgnoreCase(target.getScheme()) && (host.equalsIgnoreCase(target.getEncodedAuthority())
                || (host + ":443").equalsIgnoreCase(target.getEncodedAuthority()));
    }

    private void closeWeb() {
        if (web == null) return;
        if (web.getParent() instanceof android.view.ViewGroup parent) parent.removeView(web);
        web.destroy();
        web = null;
    }

    @Override protected void onDestroy() {
        PwaApps.store(this).unregisterOnSharedPreferenceChangeListener(changes);
        closeWeb();
        super.onDestroy();
    }
}
