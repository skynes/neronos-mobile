package net.skynes.neronos;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.f2p.neron.R;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Response;

final class HomeBalance implements DefaultLifecycleObserver {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false)
            .addInterceptor(chain -> chain.proceed(new PhoneTrace(chain.request().tag(PhoneTrace.Source.class)).tag(chain.request(), "billing")))
            .callTimeout(20, TimeUnit.SECONDS).build();
    final TextView view;
    private final DragonChatActivity host;
    private final SharedPreferences cache;
    private final Runnable refresh = this::load;
    private NeronAccountChat account;
    private Call pending;
    private Billing billing;
    private boolean resumed, paying, openAfterRefresh, unauthorized, hasAmount;

    HomeBalance(DragonChatActivity host, TextView view) {
        this.host = host;
        cache = host.getSharedPreferences("home_nai", android.content.Context.MODE_PRIVATE);
        this.view = view;
        view.setVisibility(View.GONE);
        view.setOnClickListener(clicked -> click());
        host.getLifecycle().addObserver(this);
    }

    record Billing(String amount, String url) {
        static Billing parse(String raw) {
            JsonObject data = JsonParser.parseString(raw).getAsJsonObject();
            double amount = data.get("balance").getAsDouble();
            JsonObject live = data.has("live") && data.get("live").isJsonObject() ? data.getAsJsonObject("live") : null;
            JsonObject battery = data.has("battery") && data.get("battery").isJsonObject() ? data.getAsJsonObject("battery") : null;
            double spend = live == null || !live.has("nai") ? 0 : Math.max(0, live.get("nai").getAsDouble());
            if (battery != null && battery.get("active").getAsBoolean()) {
                spend = Math.max(0, spend - Math.max(0, battery.get("available").getAsDouble()));
            }
            amount -= spend;
            if (!Double.isFinite(amount)) throw new IllegalArgumentException();
            String label = String.format(Locale.ROOT, amount == Math.rint(amount) ? "%.0f" : "%.2f", amount);
            return new Billing(label, paymentUrl(data));
        }

        private static String paymentUrl(JsonObject data) {
            if (!data.has("userId") || !data.get("userId").isJsonPrimitive()
                    || !data.has("topupUrl") || !data.get("topupUrl").isJsonPrimitive()) return null;
            String user = data.get("userId").getAsString();
            HttpUrl url = HttpUrl.parse(data.get("topupUrl").getAsString());
            if (url == null || !url.isHttps() || !url.host().equals("liber.ws") || url.port() != 443
                    || !url.encodedPath().equals("/neronai") || user.isBlank()
                    || !url.queryParameterValues("user").equals(java.util.List.of(user))
                    || !"NAI".equals(url.queryParameter("swap"))) return null;
            return url.toString();
        }
    }

    void show(NeronAccountChat next) {
        if (next == account) return;
        clear();
        account = next;
        view.setVisibility(next == null ? View.GONE : View.VISIBLE);
        load();
    }

    @Override public void onResume(LifecycleOwner owner) {
        resumed = true;
        if (paying) {
            host.external(false);
            paying = false;
        }
        load();
    }

    @Override public void onPause(LifecycleOwner owner) {
        resumed = false;
        clear();
    }

    private void clear() {
        view.removeCallbacks(refresh);
        if (pending != null) pending.cancel();
        pending = null;
        billing = null;
        openAfterRefresh = false;
        unauthorized = false;
        hasAmount = false;
        view.setText("…");
        view.setContentDescription(null);
    }

    private void display(String amount) {
        hasAmount = amount != null;
        view.setText(amount == null ? "—" : amount);
        view.setContentDescription(amount == null ? host.getString(R.string.home_balance_retry)
                : host.getString(R.string.home_top_up, amount));
    }

    private void requireLogin() {
        cache.edit().clear().apply();
        billing = null;
        unauthorized = true;
        openAfterRefresh = false;
        view.setContentDescription(null);
        view.setText(R.string.dragon_login);
    }

    private void load() {
        if (!resumed || account == null || pending != null || host.isFinishing()) return;
        view.removeCallbacks(refresh);
        try {
            var request = account.billingRequest().newBuilder().tag(PhoneTrace.Source.class, host.requestSource()).build();
            String cached = cache.getString(request.tag(String.class), null);
            if (cached != null) display(cached);
            pending = CLIENT.newCall(request);
        } catch (SecurityException missing) {
            requireLogin();
            return;
        }
        pending.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                if (!call.isCanceled()) failed(call, error.getClass().getSimpleName());
            }
            @Override public void onResponse(Call call, Response response) {
                try (response) {
                    if (response.code() == 401 || response.code() == 403) {
                        host.runOnUiThread(() -> {
                            if (pending != call) return;
                            pending = null;
                            requireLogin();
                        });
                        return;
                    }
                    if (!response.isSuccessful()) { failed(call, "HTTP " + response.code()); return; }
                    complete(call, Billing.parse(response.body().string()));
                } catch (IOException | RuntimeException invalid) { failed(call, invalid.getClass().getSimpleName()); }
            }
        });
    }

    private void failed(Call call, String reason) {
        Log.w("HomeBalance", "Refresh failed: " + reason);
        complete(call, null);
    }

    private void complete(Call call, Billing result) {
        host.runOnUiThread(() -> {
            if (pending != call) return;
            pending = null;
            if (account.changed()) { host.finish(); return; }
            String key = call.request().tag(String.class);
            if (result != null) {
                billing = result;
                cache.edit().clear().putString(key, result.amount()).apply();
                display(result.amount());
            } else display(cache.getString(key, null));
            view.postDelayed(refresh, result == null ? 5000 : 10000);
            if (openAfterRefresh) {
                openAfterRefresh = false;
                if (result != null && result.url() != null) click();
                else Toast.makeText(host, R.string.home_payment_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void click() {
        if (!resumed || account == null || !host.hasWindowFocus()) return;
        if (unauthorized || !account.signedIn()) { NeronAccountChat.signIn(host); return; }
        if (billing == null || billing.url() == null) {
            openAfterRefresh = hasAmount;
            load();
            return;
        }
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(billing.url())));
            paying = true;
            host.external(true);
        } catch (ActivityNotFoundException missing) {
            Toast.makeText(host, R.string.home_payment_unavailable, Toast.LENGTH_SHORT).show();
        }
    }
}
