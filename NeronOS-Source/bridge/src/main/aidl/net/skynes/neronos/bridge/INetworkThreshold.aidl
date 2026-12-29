package net.skynes.neronos.bridge;

import net.skynes.neronos.bridge.ISimGrant;

interface INetworkThreshold {
    String change(int subscriptionId, String action, long bytes, ISimGrant grant);
}
