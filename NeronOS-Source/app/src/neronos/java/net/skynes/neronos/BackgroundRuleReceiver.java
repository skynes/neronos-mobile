package net.skynes.neronos;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.f2p.neron.classes.device.AgentJobs;

/** Boot-safe one-shot time rule receiver. Claim-before-execute prevents duplicate delivery. */
public final class BackgroundRuleReceiver extends BroadcastReceiver {
    static final String ACTION_POLICY_CHANGED = BackgroundRuleStore.POLICY_CHANGED;

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            AgentJobs.restore(context, true);
            return;
        }
        if (ACTION_POLICY_CHANGED.equals(action)) AgentJobs.restore(context, false);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AgentJobs.restore(context, false);
            BackgroundRuleStore.restore(context);
            BackgroundRuleExecutor.restoreInterrupted(context);
            return;
        }
        if (Intent.ACTION_POWER_CONNECTED.equals(action) || ACTION_POLICY_CHANGED.equals(action)) {
            runDueRules(context);
            return;
        }
        if (action == null || !action.startsWith(BackgroundRuleStore.FIRE)) return;
        String id = intent.getStringExtra("id");
        long at = intent.getLongExtra("at", -1);
        if (BackgroundRuleStore.shouldDeferForCharging(context, id, at)) return;
        BackgroundRuleStore.Rule rule = BackgroundRuleStore.claim(context, id, at);
        if (rule != null) BackgroundRuleExecutor.execute(context, rule);
    }

    private static void runDueRules(Context context) {
        if (BackgroundRuleStore.shouldDeferForCharging(
                BackgroundRuleStore.chargingOnly(context),
                BackgroundRuleStore.isExternallyPowered(context))) return;
        for (BackgroundRuleStore.Rule due : BackgroundRuleStore.dueTimed(context,
                System.currentTimeMillis())) {
            BackgroundRuleStore.Rule claimed = BackgroundRuleStore.claim(context, due.id(), due.at());
            if (claimed != null) BackgroundRuleExecutor.execute(context, claimed);
        }
    }
}
