package com.f2p.neron.classes.device;

import android.app.Activity;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.EditText;
import com.f2p.neron.R;
import com.google.gson.JsonObject;
import net.skynes.neronos.bridge.SimPolicy;

public final class EsimInput {
    private static EsimInput pending;
    private final String scope, grant, id = java.util.UUID.randomUUID().toString();
    private final long expires = SystemClock.elapsedRealtime() + 300000;
    final String nickname;
    final boolean roaming;
    String code;

    private EsimInput(String scope, String grant, String nickname, boolean roaming) {
        this.scope = scope;
        this.grant = grant;
        this.nickname = nickname;
        this.roaming = roaming;
    }

    private static synchronized void clear(String id) {
        if (pending != null && pending.id.equals(id)) pending = null;
    }

    static synchronized JsonObject prepare(String scope, String grant, String nickname, boolean roaming) {
        var result = new JsonObject();
        if (pending != null && pending.grant.equals(grant) && SystemClock.elapsedRealtime() < pending.expires) {
            result.addProperty("status", "busy");
            return result;
        }
        pending = new EsimInput(scope, grant, nickname, roaming);
        String id = pending.id;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> clear(id), 300000);
        result.addProperty("request_id", id);
        result.addProperty("status", "awaiting_local_input");
        return result;
    }

    static synchronized EsimInput consume(String scope, String grant, String id) {
        var input = pending;
        if (input == null || !input.scope.equals(scope) || !input.grant.equals(grant) || !input.id.equals(id)
                || input.code == null || SystemClock.elapsedRealtime() >= input.expires) return null;
        pending = null;
        return input;
    }

    static synchronized boolean submit(String grant, String id, String code) {
        if (pending == null || !pending.grant.equals(grant) || !pending.id.equals(id) || pending.code != null
                || SystemClock.elapsedRealtime() >= pending.expires || !SimPolicy.validCode(code)) return false;
        pending.code = code;
        return true;
    }

    public static synchronized void show(Activity owner) {
        var input = pending;
        if (input == null || !input.grant.equals(RemoteAccess.fullGrant(owner)) || input.code != null
                || SystemClock.elapsedRealtime() >= input.expires) {
            android.widget.Toast.makeText(owner, R.string.esim_no_request, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String id = input.id;
        var field = new EditText(owner);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setImportantForContentCapture(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        field.setSaveEnabled(false);
        field.setFilterTouchesWhenObscured(true);
        var dialog = new android.app.AlertDialog.Builder(owner).setTitle(R.string.esim_input)
                .setMessage(owner.getString(R.string.esim_prompt, input.nickname, owner.getString(input.roaming
                        ? R.string.esim_on : R.string.esim_off), id)).setView(field)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(ignored -> field.getText().clear());
        dialog.show();
        var confirm = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        confirm.setFilterTouchesWhenObscured(true);
        confirm.setOnClickListener(view -> {
            if (!dialog.getWindow().getDecorView().hasWindowFocus() || owner.getDisplay().getDisplayId() != 0
                    || owner.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) return;
            if (submit(RemoteAccess.fullGrant(owner), id, field.getText().toString())) dialog.dismiss();
            else field.setError(owner.getString(R.string.esim_invalid));
        });
    }
}
