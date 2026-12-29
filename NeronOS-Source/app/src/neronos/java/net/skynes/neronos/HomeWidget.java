package net.skynes.neronos;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.util.Base64;
import android.view.MotionEvent;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

final class HomeWidget extends FrameLayout {
    private WebView browser;
    private String state;
    private boolean ready, interactive;
    private volatile boolean disposed;

    @SuppressLint("SetJavaScriptEnabled")
    HomeWidget(Context context, String desk, String key, String html) {
        super(context);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        try {
            var program = WidgetProgram.split(html);
            browser = new WebView(context);
            browser.setBackgroundColor(Color.TRANSPARENT);
            browser.setLongClickable(false);
            browser.setOnLongClickListener(view -> true);
            browser.setVerticalScrollBarEnabled(false);
            browser.setHorizontalScrollBarEnabled(false);
            browser.setDownloadListener((url, agent, disposition, mime, length) -> {});
            var settings = browser.getSettings();
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            settings.setDomStorageEnabled(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setJavaScriptEnabled(true);
            browser.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    var url = request.getUrl();
                    if (!disposed && interactive && !program.body().isEmpty() && request.isForMainFrame() && request.hasGesture()
                            && !request.isRedirect() && "neron".equals(url.getScheme()) && url.isOpaque()) {
                        WidgetProgram.tap(context, desk, key, url.getSchemeSpecificPart(), () -> !disposed, status -> {
                            if (!status.equals("done")) android.widget.Toast.makeText(context,
                                    context.getString(com.f2p.neron.R.string.scene_program_error, status), android.widget.Toast.LENGTH_SHORT).show();
                        });
                    }
                    return true;
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    if ("data".equals(request.getUrl().getScheme())) return null;
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }

                @Override public void onPageFinished(WebView view, String url) {
                    ready = true;
                    publish();
                }

                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    dispose();
                    return true;
                }
            });
            addView(browser, -1, -1);
            String source = """
                    <!doctype html><meta charset=utf-8>
                    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'; frame-src 'none'">
                    <meta name=viewport content="width=device-width,initial-scale=1,user-scalable=no">
                    <style>body{margin:0;color:white;font:16px system-ui;overflow:hidden;user-select:none}a{color:inherit;text-decoration:none}</style>
                    """ + program.markup();
            browser.loadData(Base64.encodeToString(source.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP), "text/html", "base64");
        } catch (RuntimeException unavailable) { dispose(); }
    }

    void update(JsonObject data, boolean interactive) {
        this.interactive = interactive;
        setImportantForAccessibility(interactive ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        String next = data.toString();
        if (next.equals(state)) return;
        state = next;
        publish();
    }

    private void publish() {
        if (!ready || browser == null || state == null) return;
        browser.evaluateJavascript("""
                (values => {
                  for (const node of document.querySelectorAll('[data-bind]')) {
                    const value = values[node.dataset.bind];
                    if (Object.hasOwn(values,node.dataset.bind)) {
                      if (node.matches('meter,progress')) node.value=Number(value);
                      else node.textContent=String(value);
                    }
                  }
                })(""" + state + ")", null);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return interactive && super.dispatchTouchEvent(event);
    }

    void dispose() {
        disposed = true;
        if (browser == null) return;
        removeView(browser);
        browser.destroy();
        browser = null;
    }
}
