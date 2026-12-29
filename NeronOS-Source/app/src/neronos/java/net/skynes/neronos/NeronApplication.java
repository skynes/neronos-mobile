package net.skynes.neronos;

import androidx.lifecycle.ProcessLifecycleOwner;
import com.f2p.neron.App;

public final class NeronApplication extends App {
    @Override public void onCreate() {
        super.onCreate();
        if (android.os.Build.VERSION.SDK_INT >= 36) PhoneHealth.observeTethering(this);
        ProcessLifecycleOwner.get().getLifecycle().addObserver(SystemLink.INSTANCE);
    }
}
