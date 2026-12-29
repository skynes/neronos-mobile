package net.skynes.neronos.runtime;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Read back the framework's config, not just the options requested from its builder. */
final class AvfProfile {
    private AvfProfile() {}

    private static Object read(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static void require(Object target, String method, Object expected) throws ReflectiveOperationException {
        if (!Objects.equals(expected, read(target, method))) throw new SecurityException("AVF profile: " + method);
    }

    static void verify(Object spec, Path root, String name, String[] params, boolean media)
            throws ReflectiveOperationException {
        require(spec, "getMemoryBytes", (media ? (long)MediaAdmission.RAM : 512L) << 20);
        require(spec, "getCpuTopology", spec.getClass().getField("CPU_TOPOLOGY_ONE_CPU").getInt(null));
        require(spec, "getDebugLevel", spec.getClass().getField("DEBUG_LEVEL_FULL").getInt(null));
        require(spec, "isProtectedVm", false);
        require(spec, "isVmOutputCaptured", true);
        require(spec, "isVmConsoleInputSupported", media);
        require(spec, "isConnectVmConsole", false);
        require(spec, "isEncryptedStorageEnabled", false);
        require(spec, "getPayloadBinaryName", null);
        require(spec, "getPayloadConfigPath", null);
        require(spec, "getExtraApks", List.of());

        Object image = read(spec, "getCustomImageConfig");
        if (image == null) throw new SecurityException("missing AVF image");
        require(image, "getName", name);
        require(image, "getKernelPath", root.resolve("kernel").toString());
        require(image, "getInitrdPath", root.resolve("initrd").toString());
        if (!Arrays.equals(params, (String[])read(image, "getParams"))) throw new SecurityException("AVF boot args");
        require(image, "useNetwork", false);
        for (String method : new String[]{"getDisks", "getSharedPaths"}) {
            if (!(read(image, method) instanceof Object[] entries) || entries.length != 0)
                throw new SecurityException("AVF storage: " + method);
        }
        for (String method : new String[]{"getBootloaderPath", "getPflashPaths", "getUsbConfig", "getAudioConfig",
                "getDisplayConfig", "getGpuConfig", "getSmbiosOptions"}) require(image, method, null);
        for (String method : new String[]{"useAutoMemoryBalloon", "useKeyboard", "useMouse", "useSwitches",
                "useTouch", "useTrackpad"}) require(image, method, false);
    }
}
