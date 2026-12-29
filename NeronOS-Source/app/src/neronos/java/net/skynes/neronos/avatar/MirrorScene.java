package net.skynes.neronos.avatar;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AttributeSet;
import android.widget.FrameLayout;
import com.f2p.neron.R;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;

public final class MirrorScene extends FrameLayout {
    private final SharedPreferences positions;
    private final MirrorActor primary;
    private final MirrorActor companion;

    public MirrorScene(Context context, AttributeSet attrs) {
        super(context, attrs);
        positions = context.getSharedPreferences("home_characters_v1", Context.MODE_PRIVATE);
        primary = new MirrorActor(context, positions, false);
        companion = new MirrorActor(context, positions, true);
        primary.partner(companion);
        companion.partner(primary);
        primary.setContentDescription(context.getString(R.string.mirror_play));
        companion.setContentDescription(context.getString(R.string.scene_companion));
        addView(primary);
        addView(companion);
        showPair(positions.getBoolean("companion.visible", false));
    }

    private void showPair(boolean shown) {
        primary.setPaired(shown);
        companion.setVisibility(shown ? VISIBLE : GONE);
    }

    public boolean companionShown() { return companion.getVisibility() == VISIBLE; }

    public void setCompanionShown(boolean shown) {
        showPair(shown);
        positions.edit().putBoolean("companion.visible", shown).apply();
    }

    public void setDesks(IntConsumer turn, BiPredicate<Float, Float> behind,
                         BiPredicate<Float, Float> drop, Runnable explore) {
        primary.setDesks(turn, behind, drop, explore);
    }

    public void setLayer(boolean present, boolean interactive) { primary.setLayer(present, interactive); }
    public boolean participates() { return primary.participates(); }
    public boolean playing() { return primary.playing(); }
    public boolean teamReady() { return playing() && companionShown() && companion.playing(); }
    public float companionHandX() { return companion.handX(); }
    public float companionHandY() { return companion.handY(); }

    public void rally(boolean passing) {
        primary.react(passing ? AvatarState.Gesture.WAVE : AvatarState.Gesture.NOD);
        companion.react(passing ? AvatarState.Gesture.NOD : AvatarState.Gesture.WAVE);
    }

    public void celebrate() {
        primary.react(AvatarState.Gesture.LAUGH);
        companion.react(AvatarState.Gesture.LAUGH);
    }
    public float handX() { return primary.handX(); }
    public float handY() { return primary.handY(); }
    public void interact(String action, float left, float top) { primary.interact(action, left, top); }

    public boolean covers(float left, float top) {
        return (companionShown() && companion.covers(left, top)) || primary.covers(left, top);
    }

    public void cross(int direction) {
        primary.cross(direction);
        if (companionShown()) companion.cross(direction);
    }

    public void setPaused(boolean paused) {
        primary.setPaused(paused);
        companion.setPaused(paused);
    }

    public void behindQuestion(boolean value) {
        primary.behindQuestion(value);
        companion.behindQuestion(value);
    }
}
