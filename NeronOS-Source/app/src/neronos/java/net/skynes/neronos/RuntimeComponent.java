package net.skynes.neronos;

import android.content.pm.PackageManager;
import java.io.File;
import java.util.List;

enum RuntimeComponent {
    GMS("microG Services", "microg.bin", "com.google.android.gms",
            "1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382"),
    COMPANION("microG Companion", "companion.bin", "com.android.vending",
            "3f1bde2f72bca746fbb53b61a32c2a85fcb026f886ee96d6fe9a05de9a6c6d5b"),
    TERMUX("Termux", "termux.bin", "com.termux",
            "e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec");

    final String title, filename, packageName, sha256;

    RuntimeComponent(String title, String filename, String packageName, String sha256) {
        this.title = title;
        this.filename = filename;
        this.packageName = packageName;
        this.sha256 = sha256;
    }

    File file() { return new File("/product/etc/neron", filename); }

    String signer() {
        return this == TERMUX ? "228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42"
                : "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165";
    }

    boolean accepts(String name, List<String> signers, File apk) throws Exception {
        if (!packageName.equals(name) || !signers.equals(List.of(signer()))) return false;
        return sha256.equals(AppPackageOperations.digest(apk));
    }

    enum State { MISSING, TRUSTED, CONFLICT }

    State state(PackageManager manager) {
        try {
            var info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
            return AppPackageOperations.digests(info).equals(List.of(signer())) ? State.TRUSTED : State.CONFLICT;
        } catch (PackageManager.NameNotFoundException absent) {
            return State.MISSING;
        }
    }
}
