package net.skynes.neronos.bridge;

// Independent from INeronSystem v1. Never expose a serial getter or an arbitrary signing oracle.
interface IOsEnrollment {
    const int PROTOCOL = 1;
    int getProtocol();
    @nullable byte[] registration(String challenge);
    @nullable byte[] status(String challenge, String deviceId);
    @nullable byte[] start(String challenge, String deviceId, @nullable String bindingId);
    @nullable byte[] bind(String challenge, String deviceId, @nullable String bindingId, String code);
    @nullable byte[] logout(String deviceId, String bindingId);
    @nullable byte[] profile(String challenge, String deviceId, String bindingId);
    @nullable byte[] worker(String challenge, String deviceId, String bindingId);
}
