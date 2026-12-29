package net.skynes.neronos.bridge;

import android.app.PendingIntent;

// No shell, arbitrary intents, generic settings keys or client-provided target UIDs.
interface INeronSystem {
    const int PROTOCOL = 1;
    int getProtocol();
    int getStatusFlags();
    @nullable PendingIntent requestWifiConfirmation(boolean enable);
}
