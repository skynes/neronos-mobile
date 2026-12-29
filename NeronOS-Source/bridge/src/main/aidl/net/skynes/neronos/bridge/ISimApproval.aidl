package net.skynes.neronos.bridge;

interface ISimApproval {
    String claim(String requestId, String operation, int subscriptionId);
}
