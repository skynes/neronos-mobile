package net.skynes.neronos;

import android.app.KeyguardManager;
import android.app.assist.AssistStructure;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.view.View;

import java.util.UUID;
import java.util.function.Consumer;
import net.skynes.neronos.vision.VisionProvider;

public final class NeronAssistant extends VoiceInteractionService {
    @Override public void onReady() {
        super.onReady();
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_SCREENSHOT);
        if (android.os.Build.VERSION.SDK_INT >= 36) {
            try {
                VoiceInteractionService.class.getMethod("setInvocationEffectEnabled", boolean.class).invoke(this, true);
            } catch (ReflectiveOperationException | SecurityException unsupported) {
                android.util.Log.d("NeronAssistant", "System squeeze unavailable");
            }
        }
    }

    public static final class Sessions extends VoiceInteractionSessionService {
        @Override public VoiceInteractionSession onNewSession(Bundle args) {
            return new Session(this);
        }
    }

    static final class Session extends VoiceInteractionSession {
        private static Session active;
        private final Handler main = new Handler(Looper.getMainLooper());
        private String token;
        private VisionProvider.Frame snapshot;
        private String text;
        private Consumer<String> receiver;
        private final Runnable timeout = () -> deliver("");

        Session(Context context) { super(context); }

        @Override public void onPrepareShow(Bundle args, int flags) { setUiEnabled(false); }

        @Override public void onShow(Bundle args, int flags) {
            clear();
            if (getContext().getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                finish();
                return;
            }
            active = this;
            token = UUID.randomUUID().toString();
            main.postDelayed(timeout, 4000);
            String invocation = token;
            ScreenHandle.voiceScreen(frame -> {
                if (active != this || !invocation.equals(token)) {
                    if (frame != null) frame.close();
                    return;
                }
                snapshot = frame;
                startAssistantActivity(new Intent(getContext(), AssistantActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        .putExtra("invocation", token)
                        .putExtra("started", android.os.SystemClock.elapsedRealtime()));
            });
        }

        static VisionProvider.Frame takeScreen(Intent intent) {
            if (active == null || !active.token.equals(intent.getStringExtra("invocation"))) return null;
            var frame = active.snapshot;
            active.snapshot = null;
            return frame;
        }

        static boolean connect(Intent intent, Consumer<String> listener) {
            if (active == null || !active.token.equals(intent.getStringExtra("invocation"))) return false;
            active.receiver = listener;
            if (active.text != null) active.deliver(active.text);
            return true;
        }

        static void disconnect(Intent intent) {
            if (active != null && active.token.equals(intent.getStringExtra("invocation"))) {
                Session session = active;
                session.clear();
                session.finish();
            }
        }

        @Override public void onHandleAssist(AssistState state) {
            if (active != this || !state.isFocused() || text != null) return;
            AssistStructure structure = state.getAssistStructure();
            StringBuilder content = new StringBuilder();
            if (structure != null && !getContext().getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                int remaining = 600;
                for (int index = 0; index < structure.getWindowNodeCount() && remaining > 0; index++) {
                    remaining = collect(structure.getWindowNodeAt(index).getRootViewNode(), content, remaining, 0);
                }
            }
            deliver(content.toString().strip());
        }

        private static int collect(AssistStructure.ViewNode node, StringBuilder content, int budget, int depth) {
            if (depth > 48 || node.isAssistBlocked() || node.getVisibility() != View.VISIBLE
                    || node.getInputType() != 0 || node.getAlpha() == 0) return budget - 1;
            CharSequence label = node.getText();
            if (label == null || label.length() == 0) label = node.getContentDescription();
            if (label != null && label.length() > 0 && content.length() < 1200) {
                content.append(label, 0, Math.min(label.length(), 1200 - content.length())).append('\n');
            }
            budget--;
            for (int index = 0; index < node.getChildCount() && budget > 0 && content.length() < 1200; index++) {
                budget = collect(node.getChildAt(index), content, budget, depth + 1);
            }
            return budget;
        }

        private void deliver(String value) {
            main.removeCallbacks(timeout);
            if (receiver == null) {
                text = value;
                return;
            }
            text = "";
            Consumer<String> listener = receiver;
            receiver = null;
            listener.accept(value);
        }

        private void clear() {
            if (snapshot != null) snapshot.close();
            snapshot = null;
            if (active == this) active = null;
            main.removeCallbacks(timeout);
            receiver = null;
            text = null;
            token = null;
        }

        @Override public void onHide() { clear(); super.onHide(); }
        @Override public void onDestroy() { clear(); super.onDestroy(); }
    }
}
