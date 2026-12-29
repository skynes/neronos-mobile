package net.skynes.neronos.system;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.UserManager;
import net.skynes.neronos.bridge.ISimGrant;
import net.skynes.neronos.bridge.WifiPolicy;
import org.json.JSONObject;

final class WifiStation {
    private static String status(String state) {
        return new JSONObject(java.util.Map.of("status", state)).toString();
    }

    static String read(Context context) {
        try {
            var wifi = context.getSystemService(WifiManager.class);
            if (wifi == null) return status("unsupported");
            var result = new JSONObject().put("status", "done").put("enabled", wifi.isWifiEnabled());
            WifiInfo info = wifi.getConnectionInfo();
            boolean associated = wifi.isWifiEnabled() && info != null && info.getSupplicantState() == SupplicantState.COMPLETED;
            result.put("connected", associated);
            if (!associated) return result.toString();
            String ssid = WifiPolicy.unquote(info.getSSID());
            result.put("ssid_available", ssid != null).put("ssid", ssid);
            int strength = info.getRssi();
            if (strength > -127 && strength <= 0) result.put("rssi_dbm", strength)
                    .put("signal_level", wifi.calculateSignalLevel(strength)).put("signal_max", wifi.getMaxSignalLevel());
            if (info.getFrequency() > 0) result.put("frequency_mhz", info.getFrequency());
            if (info.getRxLinkSpeedMbps() > 0) result.put("rx_link_mbps", info.getRxLinkSpeedMbps());
            if (info.getTxLinkSpeedMbps() > 0) result.put("tx_link_mbps", info.getTxLinkSpeedMbps());
            result.put("security", switch (info.getCurrentSecurityType()) {
                case WifiInfo.SECURITY_TYPE_PSK -> "WPA/WPA2-Personal";
                case WifiInfo.SECURITY_TYPE_SAE -> "WPA3-Personal";
                case WifiInfo.SECURITY_TYPE_OPEN -> "open";
                case WifiInfo.SECURITY_TYPE_OWE -> "OWE";
                case WifiInfo.SECURITY_TYPE_WEP -> "WEP";
                case WifiInfo.SECURITY_TYPE_EAP, WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
                        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "enterprise";
                default -> "unknown";
            });
            var connectivity = context.getSystemService(ConnectivityManager.class);
            var caps = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                result.put("default_wifi_validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                result.put("captive_portal", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL));
            }
            return result.toString();
        } catch (Exception unavailable) { return status("unavailable"); }
    }

    static synchronized String connect(Context context, String ssid, String password, ISimGrant grant) {
        try {
            var users = context.getSystemService(UserManager.class);
            if (!WifiPolicy.validSsid(ssid) || !WifiPolicy.validPassword(password) || grant == null || !grant.active()
                    || !users.isSystemUser() || !users.isUserUnlocked() || users.hasUserRestriction(UserManager.DISALLOW_CONFIG_WIFI)
                    || users.hasUserRestriction(UserManager.DISALLOW_ADD_WIFI_CONFIG)) return status("blocked");
            var wifi = context.getSystemService(WifiManager.class);
            if (wifi == null || !wifi.isWifiEnabled()) return status("wifi_disabled");
            var current = wifi.getConnectionInfo();
            if (current != null && current.getSupplicantState() == SupplicantState.COMPLETED
                    && ssid.equals(WifiPolicy.unquote(current.getSSID()))) return status("already_connected");
            boolean psk = false, sae = false, visible = false;
            for (var scan : wifi.getScanResults()) {
                if (!ssid.equals(scan.SSID)) continue;
                visible = true;
                for (int security : scan.getSecurityTypes()) {
                    if (security == WifiInfo.SECURITY_TYPE_PSK) psk = true;
                    if (security == WifiInfo.SECURITY_TYPE_SAE) sae = true;
                }
            }
            if (!visible) return status("network_not_visible");
            if (!psk && !sae) return status("unsupported_security");
            int security = sae && wifi.isWpa3SaeSupported() ? WifiConfiguration.SECURITY_TYPE_SAE : WifiConfiguration.SECURITY_TYPE_PSK;
            if (!psk && security == WifiConfiguration.SECURITY_TYPE_PSK) return status("unsupported_security");
            var config = new WifiConfiguration();
            config.SSID = '"' + ssid + '"';
            config.setSecurityParams(security);
            config.preSharedKey = '"' + password + '"';
            if (!grant.active()) return status("blocked");
            var added = wifi.addNetworkPrivileged(config);
            if (added.networkId < 0) return status("save_failed");
            if (!grant.active()) return status("saved_not_selected");
            return status(wifi.enableNetwork(added.networkId, true) ? "submitted" : "saved_not_selected");
        } catch (SecurityException denied) { return status("permission_denied"); }
        catch (Exception unavailable) { return status("unknown"); }
    }
}
