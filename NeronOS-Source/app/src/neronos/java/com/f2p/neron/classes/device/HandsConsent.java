package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.WindowManager;
import com.f2p.neron.R;

public final class HandsConsent extends Activity {
    static volatile boolean reviewingRecipe;
    private HandsService.Session review;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        String token = getIntent().getStringExtra("token");
        var session = HandsService.pending(token);
        if (session == null) { finish(); return; }
        if (getIntent().getBooleanExtra("recipe", false)) {
            showRecipe(session);
            return;
        }
        if (session.active) { HandsService.end(session); finish(); return; }
        int[] minutes = { 2, 30, 60 };
        var explanation = new android.widget.TextView(this);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        explanation.setPadding(padding, padding, padding, padding / 2);
        explanation.setText(getString(R.string.hands_prompt, session.label()));
        var prompt = new AlertDialog.Builder(this)
                .setCustomTitle(explanation)
                .setSingleChoiceItems(R.array.hands_durations, 0, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (hasWindowFocus() || ((AlertDialog) dialog).getWindow().getDecorView().hasWindowFocus()) {
                        int selected = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                        if (selected >= 0 && selected < minutes.length) HandsService.approve(this, session, minutes[selected]);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(dialog -> {
                    if (!session.active) HandsService.end(session);
                    finish();
                }).show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        prompt.getListView().setFilterTouchesWhenObscured(true);
    }

    private void showRecipe(HandsService.Session session) {
        var draft = session.review;
        if (draft == null || !session.active || !session.control || !session.live()) { finish(); return; }
        review = session;
        reviewingRecipe = true;
        StringBuilder actions = new StringBuilder();
        for (String step : draft.steps()) {
            if (step.startsWith("tap:")) actions.append("• ").append(step.split(":", 3)[2]).append('\n');
        }
        var offer = session.backgroundOffer;
        boolean assisted = session.handoffScreen != null;
        boolean authorized = offer != null && offer.authorization() != null;
        var background = new android.widget.CheckBox(this);
        background.setFilterTouchesWhenObscured(true);
        background.setText(offer != null ? R.string.hands_recipe_background : R.string.hands_recipe_isolated);
        String message = getString(R.string.hands_recipe_prompt, draft.phrase(), session.label(), actions, draft.lastScreen());
        var builder = new AlertDialog.Builder(this);
        if (authorized) message = getString(R.string.auth_consent, draft.phrase(), session.label(), offer.consent());
        else if (assisted) message = getString(R.string.hands_prepare_prompt, draft.phrase(), session.label(), actions, draft.lastScreen());
        else if (offer != null || session.isolatedUid >= 10000) builder.setView(background);
        if (!authorized && offer != null) {
            message = getString(R.string.hands_recipe_terms, offer.consent()) + "\n\n" + message;
        }
        var prompt = builder.setTitle(assisted ? R.string.hands_prepare_title : R.string.hands_recipe_title)
                .setMessage(message)
                .setPositiveButton(R.string.hands_recipe_allow, (dialog, which) -> {
                    boolean saved = false;
                    if (((AlertDialog) dialog).getWindow().getDecorView().hasWindowFocus() && session.live()) {
                        try {
                            var result = HandsRecipe.manage(this, session.scope, session.grant, "save", draft.phrase(), draft,
                                    authorized || background.isChecked() ? offer : null, assisted || background.isChecked() ? session.isolatedUid : -1,
                                    session.handoffScreen);
                            saved = result.get("status").getAsString().equals("saved");
                        } catch (Exception unavailable) { saved = false; }
                    }
                    android.widget.Toast.makeText(this, saved ? R.string.hands_recipe_saved : R.string.hands_recipe_failed,
                            android.widget.Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(dialog -> finish()).create();
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    @Override protected void onDestroy() {
        if (review != null) {
            if (!isChangingConfigurations()) HandsService.end(review);
            reviewingRecipe = false;
        }
        super.onDestroy();
    }
}
