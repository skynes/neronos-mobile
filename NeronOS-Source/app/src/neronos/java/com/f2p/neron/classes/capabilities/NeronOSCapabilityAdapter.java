package com.f2p.neron.classes.capabilities;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import net.skynes.neronos.SystemLink;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.INeronSystem;
import org.json.JSONObject;

/** Distribution-specific replacement. One immutable snapshot per response, no Binder calls from JS. */
public final class NeronOSCapabilityAdapter implements NeronCapabilityAdapter {
    private final Context context;
    private final Integer flags = SystemLink.INSTANCE.snapshot();

    public NeronOSCapabilityAdapter(Context context) { this.context = context.getApplicationContext(); }
    public static boolean isAvailable(Context context) { return true; } // Only built into this distribution.
    @Override public String getPlatformId() { return "neronos"; }
    @Override public String getPlatformName() { return "NeronOS"; }

    @Override public JSONObject getPlatformInfo() {
        JSONObject info = new JSONObject();
        StockAndroidCapabilityAdapter.put(info, "id", getPlatformId());
        StockAndroidCapabilityAdapter.put(info, "name", getPlatformName());
        StockAndroidCapabilityAdapter.put(info, "system_package", BridgePolicy.SYSTEM);
        StockAndroidCapabilityAdapter.put(info, "system_app",
                (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0);
        StockAndroidCapabilityAdapter.put(info, "system_service", flags == null ? "not_connected" : "available");
        if (flags != null) {
            StockAndroidCapabilityAdapter.put(info, "protocol", INeronSystem.PROTOCOL);
            StockAndroidCapabilityAdapter.put(info, "rom_pair", (flags & BridgePolicy.ROM) != 0);
            StockAndroidCapabilityAdapter.put(info, "usb_audio_input", (flags & BridgePolicy.USB_INPUT) != 0);
            StockAndroidCapabilityAdapter.put(info, "wired_audio_input", (flags & BridgePolicy.WIRED_INPUT) != 0);
            if ((flags & BridgePolicy.HAS_WIFI) != 0) {
                StockAndroidCapabilityAdapter.put(info, "wifi_enabled", (flags & BridgePolicy.WIFI_ON) != 0);
            }
        }
        return info;
    }

    @Override public JSONObject getCapabilities() {
        JSONObject capabilities = new StockAndroidCapabilityAdapter(context).getCapabilities();
        StockAndroidCapabilityAdapter.putCapability(capabilities, "neronos.system_service",
                flags == null ? "not_connected" : "supported", false);
        for (String name : new String[]{"vpn.control", "hotspot.control", "package.control",
                "background.app_orchestration", "project_roots"}) {
            StockAndroidCapabilityAdapter.putCapability(capabilities, name, "unavailable", false);
        }
        return capabilities;
    }
}
