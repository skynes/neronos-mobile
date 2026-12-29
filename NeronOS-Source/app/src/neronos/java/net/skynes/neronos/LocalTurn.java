package net.skynes.neronos;

import android.content.Context;
import android.os.Process;

import java.util.UUID;

import static com.f2p.neron.classes.capabilities.PolicyEngine.*;

/** Parameters for a foreground command. Never put the turn or a Step into history or a saved state. */
record LocalTurn(Scope scope, Source source, UUID id) {
    static Scope newScope(Context context) {
        return new Scope(Process.myUid(), context.getDeviceId(), UUID.randomUUID());
    }

    Step step(int number, UUID call, Operation operation, String target, String arguments) {
        return new Step(scope, source, id, number, call, operation, target, arguments);
    }

    Step command(LocalCommand command, UUID call) {
        return switch (command) {
            case TIME, DATE, BATTERY, STORAGE -> step(1, call, Operation.READ, command.name(), "");
            case LIGHT_ON, LIGHT_OFF -> torch(1, call, command == LocalCommand.LIGHT_ON);
            case PLAY_MUSIC, PAUSE_MUSIC, NEXT_TRACK, PREVIOUS_TRACK ->
                    step(1, call, Operation.MEDIA_KEY, "android.media", command.name());
            case VOLUME_UP, VOLUME_DOWN ->
                    step(1, call, Operation.MEDIA_KEY, "android.media.STREAM_MUSIC", command.name());
            case JAZZ, RADIO -> step(1, call, Operation.OPEN_LINK, MediaActions.link(command), "");
            // No effect outside our UI. The final choice has its own bound step and call ID.
            case APPS, MOVIE, ALARM, WIFI_ON, WIFI_OFF, BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF,
                    POWER_SAVE_ON, POWER_SAVE_OFF,
                    BRIGHTNESS_UP, BRIGHTNESS_DOWN, ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT ->
                    step(1, call, Operation.PREVIEW, command.name(), "");
            case UNKNOWN, LIGHT_CHOICE -> throw new IllegalArgumentException("No concrete action");
        };
    }

    Step torch(int number, UUID call, boolean enabled) {
        return step(number, call, Operation.TORCH, "torch.set", "enabled=" + enabled);
    }
}
