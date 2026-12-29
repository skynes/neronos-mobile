package net.skynes.neronos.system;

import android.content.Context;
import android.telephony.SubscriptionManager;
import android.telephony.euicc.EuiccManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class SimStatus {
    private SimStatus() {}

    static String read(Context context) {
        try {
            var subscriptions = context.getSystemService(SubscriptionManager.class);
            var euicc = context.getSystemService(EuiccManager.class);
            if (subscriptions == null) return null;
            var profiles = new JSONArray();
            for (var info : subscriptions.getAllSubscriptionInfoList()) {
                boolean active = info.getSimSlotIndex() >= 0;
                if (!active && !info.isEmbedded()) continue;
                var profile = new JSONObject().put("subscription_id", info.getSubscriptionId())
                        .put("esim", info.isEmbedded()).put("active", active)
                        .put("carrier_id", info.getCarrierId());
                if (active) profile.put("slot", info.getSimSlotIndex());
                String carrier = String.valueOf(info.getCarrierName());
                if (info.getCarrierName() != null && carrier.matches("[\\p{L}\\p{M} .&+_-]{1,48}")) {
                    profile.put("carrier", carrier);
                }
                profiles.put(profile);
            }
            return new JSONObject().put("status", "done").put("profiles", profiles)
                    .put("system_esim_write", SimOperationActivity.canManage(context))
                    .put("system_esim_delete", SimOperationActivity.canEdit(context))
                    .put("system_esim_edit", SimOperationActivity.canEdit(context))
                    .put("system_data_switch", SimOperationActivity.canSelect(context))
                    .put("system_esim_provision", SimProvisionJob.preflight(context))
                    .put("euicc_enabled", euicc != null && euicc.isEnabled())
                    .put("default_data_id", SubscriptionManager.getDefaultDataSubscriptionId())
                    .put("active_data_id", SubscriptionManager.getActiveDataSubscriptionId()).toString();
        } catch (RuntimeException | JSONException unavailable) {
            return null;
        }
    }
}
