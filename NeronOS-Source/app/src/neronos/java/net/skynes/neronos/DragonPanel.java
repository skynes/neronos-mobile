package net.skynes.neronos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.PathParser;
import androidx.core.graphics.ColorUtils;

import com.f2p.neron.R;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class DragonPanel extends FrameLayout {
    private final ChatPalette palette;
    private static final String PLUS = "M5 12H19M12 5V19";
    private static final String NEW_CHAT = "M13 4H5Q3 4 3 6V19Q3 21 5 21H18Q20 21 20 19V12M9 15L10 11L18 3Q19 2 20 3L21 4Q22 5 21 6L13 14Z";
    private static final String MIC = "M9 5a3 3 0 0 1 6 0v7a3 3 0 0 1 -6 0z M5 11a7 7 0 0 0 14 0M12 18v4";
    private static final String WAVE = "M3 11v2M7.5 7v10M12 3v18M16.5 8v8M21 10v4";
    private static final String SEND = "M12 20V4M5 11l7 -7 7 7";
    private static final String STOP = "M7 7H17V17H7Z";
    private static final String CLOSE = "M6 6l12 12M6 18L18 6";
    private static final String OPEN = "M14 4h6v6M20 4l-7 7M4 14v6h6M4 20l7 -7";
    private static final String COPY = "M9 8h11v13H9zM15 5V3H4v13h2";
    private static final String READ = "M3 9H6L12 4V20L6 15H3ZM16 8Q20 12 16 16M19 5Q25 12 19 19";
    private final DragonChatActivity host;
    private final boolean sheet;
    private final boolean assistant;
    private final LinearLayout stack, history, composer, answer;
    private final LinearLayout welcome;
    private final TextView source, welcomeSource;
    private final ScrollView scroll;
    private final TextView notice, thinking, name;
    private final HomeBalance balance;
    private final TextView modelPicker;
    private final TextView freshChat;
    private final FrameLayout slot;
    private ScrollView modelList;
    private final TaskRing progress;
    private int limit = 30;
    private DragonThread displayed;
    private final Icon more, action, mic, expand;
    private final FrameLayout field;
    final ImageView photo;
    final EditText input;
    final DragonWake wake;
    private float origin, horizontal;
    private boolean dragging, dismissing;
    private final View shade;
    private final LinearLayout screenActions;
    private ScreenTranslation translation;
    private ScreenTranslation original;

    DragonPanel(DragonChatActivity host) {
        super(host);
        this.host = host;
        palette = new ChatPalette(host);
        sheet = host.overlay();
        assistant = host instanceof AssistantActivity;
        setFocusableInTouchMode(true);
        shade = sheet ? new View(host) : null;
        if (sheet) {
            shade.setBackgroundColor(assistant ? 0x18000000 : 0x44000000);
            addView(shade, MATCH_PARENT, MATCH_PARENT);
            setOnClickListener(view -> dismiss());
        } else setBackgroundColor(palette.background);
        stack = column();
        setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            stack.setPadding(dp(10) + safe.left, dp(6) + safe.top, dp(10) + safe.right, dp(9) + safe.bottom);
            return insets;
        });
        stack.setGravity(Gravity.BOTTOM);
        addView(stack, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        answer = column();
        answer.setClickable(true);
        if (sheet) answer.setBackground(shape(palette.surface, 28));
        var header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (!sheet) icon(header, "M3 12a9 9 0 1 1 3 6M3 5v7h7M12 7v5l3 2", R.string.dragon_history, host::history);
        var heading = column();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        name = label("Neron", 17, palette.text);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        name.setPadding(sheet ? dp(20) : 0, 0, 0, 0);
        heading.addView(name);
        source = label("", 13, palette.accent);
        source.setSingleLine();
        source.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.addView(source);
        heading.setMinimumHeight(dp(54));
        header.addView(heading, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        if (host instanceof HomeQuestionActivity) {
            freshChat = label(host.getString(R.string.agent_new), 14, palette.accent);
            freshChat.setPaddingRelative(dp(12), 0, dp(12), 0);
            freshChat.setOnClickListener(view -> host.newChat());
            header.addView(freshChat, WRAP_CONTENT, dp(48));
        } else freshChat = null;
        expand = icon(header, OPEN, R.string.dragon_expand, host::expand);
        if (!sheet) icon(header, NEW_CHAT, R.string.agent_new, host::newChat);
        icon(header, CLOSE, android.R.string.cancel, this::dismiss);
        header.setPadding(0, 0, dp(6), 0);
        answer.addView(header);
        scroll = new ScrollView(host) {
            @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
                boolean atEnd = host instanceof HomeQuestionActivity && oldHeight > height && height > 0
                        && getScrollY() + oldHeight >= history.getHeight() - dp(2);
                super.onSizeChanged(width, height, oldWidth, oldHeight);
                if (atEnd) scrollTo(0, history.getHeight());
            }

            @Override protected void onMeasure(int width, int height) {
                if (sheet) height = MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(height),
                        getResources().getDisplayMetrics().heightPixels / 2), MeasureSpec.AT_MOST);
                super.onMeasure(width, height);
            }
        };
        history = column();
        history.setPadding(dp(19), dp(4), dp(19), dp(12));
        scroll.addView(history);
        welcome = column();
        welcome.setGravity(Gravity.CENTER);
        welcome.setVisibility(GONE);
        var greeting = label(host.getString(R.string.dragon_welcome), 29, palette.text);
        greeting.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        greeting.setGravity(Gravity.CENTER);
        welcome.addView(greeting);
        welcomeSource = label("", 15, palette.muted);
        welcomeSource.setGravity(Gravity.CENTER);
        welcomeSource.setPadding(dp(12), dp(8), dp(12), dp(22));
        welcome.addView(welcomeSource);
        var resume = label(host.getString(R.string.dragon_resume), 15, palette.accent);
        resume.setGravity(Gravity.CENTER);
        resume.setBackground(shape(palette.surface, 24));
        resume.setPadding(dp(20), dp(12), dp(20), dp(12));
        resume.setMinHeight(dp(48));
        resume.setOnClickListener(view -> host.history());
        welcome.addView(resume);
        var body = new FrameLayout(host);
        body.addView(scroll, new LayoutParams(MATCH_PARENT, sheet ? WRAP_CONTENT : MATCH_PARENT));
        if (!sheet) body.addView(welcome, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        answer.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, sheet ? WRAP_CONTENT : 0, sheet ? 0 : 1));
        slot = new FrameLayout(host);
        slot.addView(answer, new LayoutParams(MATCH_PARENT, sheet ? WRAP_CONTENT : MATCH_PARENT, Gravity.BOTTOM));
        var card = new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1);
        card.bottomMargin = dp(9);
        stack.addView(slot, card);
        if (sheet) answer.setVisibility(GONE);
        if (assistant) {
            screenActions = new LinearLayout(host);
            screenActions.setGravity(Gravity.CENTER_VERTICAL);
            screenActions.setBackground(shape(palette.surface, 26));
            var translate = label(host.getString(R.string.screen_translate), 14, palette.accent);
            translate.setPaddingRelative(0, 0, dp(12), 0);
            translate.setGravity(Gravity.CENTER_VERTICAL);
            var translateIcon = icon(screenActions, "M3 5h12M9 3v2M12 5Q11 12 4 16M6 8q2 4 6 6M12 21l5-12 5 12M14 17h6", R.string.screen_translate, host::chooseTranslation);
            translateIcon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            translate.setOnClickListener(view -> host.chooseTranslation());
            screenActions.addView(translate, WRAP_CONTENT, dp(48));
            icon(screenActions, "M3 3l18 18M9 5h11q1 0 1 1v10M4 5Q3 5 3 6v10q0 1 1 1h13M9 21h6M12 17v4", R.string.screen_forget, host::forgetScreen);
            var actions = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            actions.gravity = Gravity.END;
            actions.bottomMargin = dp(8);
            stack.addView(screenActions, actions);
        } else screenActions = null;
        composer = column();
        composer.setClickable(true);
        composer.setPadding(dp(6), sheet ? 0 : dp(6), dp(6), dp(6));
        var surface = shape(palette.surface, 31);
        surface.setStroke(dp(1), ColorUtils.setAlphaComponent(palette.accent, 100));
        composer.setBackground(surface);
        composer.setElevation(dp(12));
        composer.setOutlineAmbientShadowColor(palette.accent);
        composer.setOutlineSpotShadowColor(palette.accent);
        stack.addView(composer, MATCH_PARENT, WRAP_CONTENT);
        View grip = new View(host);
        grip.setBackground(shape(ColorUtils.setAlphaComponent(palette.accent, 130), 3));
        var handle = new LinearLayout.LayoutParams(dp(31), dp(3));
        handle.gravity = Gravity.CENTER_HORIZONTAL;
        handle.topMargin = dp(7);
        if (sheet) composer.addView(grip, handle);
        notice = label("", 14, palette.accent);
        notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        notice.setPadding(dp(15), dp(7), dp(15), dp(2));
        composer.addView(notice);
        balance = sheet ? new HomeBalance(host, label("", 14, palette.accent)) : null;
        if (balance != null) {
            var row = new LinearLayout(host);
            modelPicker = label("", 14, palette.accent);
            modelPicker.setSingleLine();
            modelPicker.setEllipsize(android.text.TextUtils.TruncateAt.END);
            modelPicker.setPaddingRelative(dp(15), 0, dp(4), 0);
            modelPicker.setOnClickListener(view -> host.chooseOverlayModel());
            row.addView(modelPicker, new LinearLayout.LayoutParams(0, dp(44), 1));
            var token = host.getDrawable(R.drawable.home_nai);
            token.setBounds(0, 0, dp(18), dp(18));
            balance.view.setCompoundDrawablesRelative(token, null, null, null);
            balance.view.setCompoundDrawablePadding(dp(5));
            balance.view.setPaddingRelative(dp(8), 0, dp(15), 0);
            row.addView(balance.view, WRAP_CONTENT, dp(44));
            composer.addView(row, MATCH_PARENT, WRAP_CONTENT);
        } else modelPicker = null;
        photo = new ImageView(host);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setVisibility(GONE);
        photo.setContentDescription(host.getString(R.string.dragon_remove));
        photo.setOnClickListener(view -> host.attach(null));
        var thumb = new LinearLayout.LayoutParams(dp(68), dp(68));
        thumb.setMargins(dp(15), dp(9), 0, 0);
        composer.addView(photo, thumb);
        field = new FrameLayout(host);
        composer.addView(field);
        input = new EditText(host);
        input.setBackground(null);
        input.setTextSize(18);
        input.setTextColor(palette.text);
        input.setHintTextColor(palette.muted);
        input.setHighlightColor(ColorUtils.setAlphaComponent(palette.accent, 80));
        input.setHint(R.string.dragon_ask);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(4);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12000)});
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        input.setOnFocusChangeListener((view, focused) -> { if (focused) host.edit(); });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { host.render(); }
        });
        field.addView(input, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        thinking = label("", 16, palette.accent);
        thinking.setMaxLines(2);
        thinking.setEllipsize(android.text.TextUtils.TruncateAt.END);
        thinking.setPaddingRelative(dp(17), dp(6), dp(56), dp(6));
        thinking.setMinHeight(dp(48));
        thinking.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        field.addView(thinking, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        progress = new TaskRing(host, palette.accent);
        var ring = new LayoutParams(dp(26), dp(26), Gravity.START | Gravity.CENTER_VERTICAL);
        ring.setMarginStart(dp(12));
        field.addView(progress, ring);
        more = icon(field, PLUS, R.string.dragon_add, host::options);
        mic = icon(field, MIC, R.string.dragon_mic, () -> host.listen(false));
        action = icon(field, WAVE, R.string.dragon_dialog, host::action);
        bottom(more, Gravity.START, 0);
        bottom(mic, Gravity.END, 50);
        bottom(action, Gravity.END, 0);
        wake = new DragonWake(host, palette.accent);
        addView(wake, MATCH_PARENT, MATCH_PARENT);
        if (assistant && ValueAnimator.areAnimatorsEnabled()) {
            shade.setAlpha(0);
            stack.setAlpha(0);
            stack.setTranslationY(dp(6));
            revealSheet();
        }
    }

    private void revealSheet() {
        var ease = new android.view.animation.PathInterpolator(.2f, 0f, 0f, 1f);
        stack.animate().translationY(0).alpha(1).setDuration(240).setInterpolator(ease).start();
        shade.animate().alpha(1).setDuration(240).setInterpolator(ease).start();
    }

    private void bottom(View view, int gravity, int margin) {
        var params = new LayoutParams(dp(48), dp(48), Gravity.BOTTOM | gravity);
        params.setMarginEnd(dp(margin));
        view.setLayoutParams(params);
    }

    void menuVisible(boolean visible) {
        closeModels();
        composer.setVisibility(visible ? INVISIBLE : VISIBLE);
    }

    void showModels(java.util.List<String> labels, int current, java.util.function.IntConsumer select) {
        var choices = column();
        choices.setPadding(dp(8), dp(8), dp(8), dp(8));
        for (int index = 0; index < labels.size(); index++) {
            int position = index;
            boolean selected = index == current;
            var row = label(labels.get(index), 15, selected ? palette.accent : palette.text);
            row.setSelected(selected);
            row.setMinHeight(dp(48));
            row.setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
            if (selected) row.setBackground(shape(ColorUtils.setAlphaComponent(palette.accent, 30), 20));
            row.setOnClickListener(view -> {
                closeModels();
                select.accept(position);
            });
            choices.addView(row, MATCH_PARENT, WRAP_CONTENT);
        }
        modelList = new ScrollView(host);
        modelList.setFocusable(false);
        modelList.setBackground(shape(palette.surface, 28));
        modelList.setClipToOutline(true);
        modelList.addView(choices);
        slot.addView(modelList, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));
        slot.setOnClickListener(view -> closeModels());
        answer.setVisibility(GONE);
        modelPicker.setText(source.getText() + "  ▴");
    }

    boolean closeModels() {
        if (modelList == null) return false;
        slot.removeView(modelList);
        modelList = null;
        slot.setOnClickListener(null);
        slot.setClickable(false);
        answer.setVisibility(displayed.turns.isEmpty() ? GONE : VISIBLE);
        modelPicker.setText(source.getText() + "  ▾");
        return true;
    }

    static String shortName(net.skynes.neronos.localai.LocalModelSpec model) {
        return model.displayName().replace(" Instruct", "").replace(" (Q4_K_M)", "");
    }

    void render(String status, boolean active, boolean sending) {
        boolean expanded = input.length() > 0 || host.hasPhoto();
        boolean hint = status.isEmpty() && !active && expanded;
        if (freshChat != null) freshChat.setVisibility(host.restoredHomeChat() && !active ? VISIBLE : GONE);
        if (balance != null) {
            if (!hint) closeModels();
            modelPicker.setVisibility(hint ? VISIBLE : GONE);
            balance.show(hint && !host.local() && displayed != null ? displayed.account : null);
        } else if (hint) status = host.getString(host.local() ? R.string.dragon_offline : R.string.dragon_disclosure);
        if (screenActions != null) screenActions.setVisibility(host.hasScreen() && !sending && !host.hasPhoto() ? VISIBLE : GONE);
        welcome.setVisibility(!sheet && !expanded && !active && displayed != null && displayed.turns.isEmpty()
                && !input.hasFocus() ? VISIBLE : GONE);
        notice.setVisibility(status.isEmpty() || sending ? GONE : VISIBLE);
        if (!status.contentEquals(notice.getText())) notice.setText(status);
        input.setVisibility(sending ? GONE : VISIBLE);
        input.setPaddingRelative(dp(expanded ? 15 : 50), dp(11), dp(expanded ? 15 : 100), dp(expanded ? 51 : 12));
        input.setMinHeight(dp(48));
        more.setVisibility(sending ? INVISIBLE : VISIBLE);
        mic.setVisibility(expanded || active ? GONE : VISIBLE);
        photo.setVisibility(host.hasPhoto() && !sending ? VISIBLE : GONE);
        int voiceLabel = host.local() ? R.string.dragon_dialog : R.string.dragon_call;
        action.show(active ? STOP : expanded ? SEND : WAVE, active ? R.string.dragon_stop : expanded ? R.string.dragon_send : voiceLabel, true);
        expand.setVisibility(sheet && !sending && photo.getVisibility() != VISIBLE ? VISIBLE : GONE);
        if (sending && !status.isEmpty() && !status.contentEquals(thinking.getText())) thinking.setText(status);
        thinking.setVisibility(sending ? VISIBLE : GONE);
        boolean tracking = sending && host instanceof HomeQuestionActivity;
        progress.setVisibility(tracking ? VISIBLE : GONE);
        if (tracking) progress.progress(host.homePercent());
        thinking.setPaddingRelative(dp(tracking ? 46 : 17), dp(6), dp(56), dp(6));
        wake.processing(sending);
    }

    void show(DragonThread thread) { show(thread, null); }

    void show(DragonThread thread, String pending) {
        closeModels();
        boolean home = host instanceof HomeQuestionActivity;
        boolean continuing = home && displayed == thread && answer.getVisibility() == VISIBLE;
        history.removeAllViews();
        if (displayed != thread) { displayed = thread; limit = 30; }
        String model = thread.localId == null ? host.getString(R.string.agent_cloud)
                : thread.automatic ? host.getString(R.string.agent_local_auto)
                : host.getString(R.string.agent_local, shortName(thread.model));
        name.setText(!sheet && !thread.turns.isEmpty() ? thread.turns.get(0).question().replace('\n', ' ') : "Neron");
        source.setText(model);
        if (modelPicker != null) modelPicker.setText(model + "  ▾");
        source.setVisibility(sheet ? GONE : VISIBLE);
        welcomeSource.setText(thread.localId == null ? R.string.dragon_disclosure : R.string.dragon_offline);
        welcome.setVisibility(!sheet && thread.turns.isEmpty() && pending == null && input.length() == 0 && !input.hasFocus() ? VISIBLE : GONE);
        int count = thread.turns.size();
        int last = pending == null ? count - 1 : count;
        if (sheet && last < 0) { answer.setVisibility(GONE); return; }
        answer.setVisibility(VISIBLE);
        int start = sheet && !home ? last : Math.max(0, count - limit);
        if (start > 0 && (!sheet || home)) {
            var earlier = label(host.getString(R.string.dragon_earlier), 16, palette.accent);
            earlier.setPadding(dp(12), dp(14), dp(12), dp(14));
            earlier.setOnClickListener(view -> {
                int height = history.getHeight();
                limit += 30;
                show(thread, pending);
                scroll.post(() -> scroll.scrollTo(0, history.getHeight() - height));
            });
            history.addView(earlier);
        }
        for (int index = start; index <= last; index++) {
            var turn = index < count ? thread.turns.get(index) : new DragonThread.Turn(pending, host.pendingPhoto(), null);
            var question = label((turn.photo() ? host.getString(R.string.dragon_image) + " · " : "") + turn.question(), 16, palette.text);
            question.setBackground(shape(palette.bubble, 22));
            question.setPadding(dp(16), dp(12), dp(16), dp(12));
            var bubble = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            bubble.gravity = Gravity.END;
            bubble.setMargins(dp(35), dp(sheet && index == start ? 2 : 14), 0, dp(14));
            history.addView(question, bubble);
            if (index == count || turn.reply().isEmpty()) {
                if (index != last) continue;
                scroll.post(() -> scroll.scrollTo(0, history.getHeight()));
                break;
            }
            var reply = label(turn.reply(), 17, palette.text);
            reply.setTextIsSelectable(true);
            reply.setLineSpacing(dp(3), 1);
            history.addView(reply);
            var tools = new LinearLayout(host);
            icon(tools, COPY, android.R.string.copy, () -> host.copy(turn.reply()));
            icon(tools, READ, R.string.dragon_read, () -> host.read(turn.reply()));
            history.addView(tools);
            if (index == last) scroll.post(() -> scroll.scrollTo(0, Math.max(0, reply.getTop() - dp(82))));
        }
        if (sheet && !continuing && ValueAnimator.areAnimatorsEnabled()) {
            answer.setTranslationY(dp(24));
            answer.setAlpha(0);
            answer.animate().alpha(1).translationY(0).setDuration(240).start();
        }
    }

    void showOriginal(android.graphics.Bitmap image) {
        original = new ScreenTranslation(host, image, java.util.List.of(), true);
        addView(original, 0, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
    }

    void recognized(java.util.List<ScreenTranslation.Block> lines) {
        if (original != null) original.addLabels(lines, true);
    }

    void removeOriginal() {
        if (original == null) return;
        closeTranslation();
        removeView(original);
        original = null;
    }

    void showTranslation(java.util.List<ScreenTranslation.Block> blocks, android.graphics.Bitmap image) {
        if (original != null) original.setVisibility(INVISIBLE);
        translation = new ScreenTranslation(host, image, blocks);
        translation.setOnClickListener(view -> closeTranslation());
        stack.setVisibility(INVISIBLE);
        addView(translation, MATCH_PARENT, MATCH_PARENT);
        translation.announceForAccessibility(host.getString(R.string.screen_original));
    }

    private boolean closeTranslation() {
        if (translation == null) return false;
        removeView(translation);
        translation = null;
        if (original != null) original.setVisibility(VISIBLE);
        stack.setVisibility(VISIBLE);
        return true;
    }

    void dismiss() {
        if (closeTranslation()) return;
        if (closeModels()) return;
        if (dismissing) return;
        if (!sheet || !ValueAnimator.areAnimatorsEnabled()) { host.dismissChat(); return; }
        dismissing = true;
        shade.animate().cancel();
        stack.animate().cancel();
        if (!assistant) stack.animate().translationY(stack.getTranslationY() + dp(24)).setDuration(150).start();
        animate().alpha(0).setDuration(assistant ? 180 : 150).setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(host::dismissChat).start();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (translation != null) return false;
        if (dismissing) return true;
        if (modelList != null) return false;
        if (!sheet) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            origin = event.getY();
            horizontal = event.getX();
            dragging = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float delta = event.getY() - origin;
            float cardTop = ((View) answer.getParent()).getTop() + answer.getTop();
            boolean body = answer.isShown() && origin > cardTop + dp(52) && origin < cardTop + answer.getHeight();
            if (body && scroll.canScrollVertically(delta > 0 ? -1 : 1)) return false;
            if (origin > composer.getTop() + dp(20) && input.canScrollVertically(delta > 0 ? -1 : 1)) return false;
            dragging = Math.abs(delta) > dp(12) && Math.abs(delta) > Math.abs(event.getX() - horizontal);
            if (dragging) {
                stack.animate().cancel();
                shade.animate().cancel();
            }
        }
        return dragging;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (dismissing) return true;
        if (!dragging) return super.onTouchEvent(event);
        float delta = event.getY() - origin;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            if (assistant) {
                float distance = Math.max(0f, delta - dp(12));
                float progress = distance / (distance + dp(64));
                stack.setTranslationY(delta < 0 ? delta * .5f : dp(32) * progress);
                stack.setAlpha(1f - progress);
            } else stack.setTranslationY(delta * .5f);
            shade.setAlpha(1f - Math.min(1f, Math.max(0f, delta / dp(68))));
        }
        else if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            boolean released = event.getActionMasked() == MotionEvent.ACTION_UP;
            if (released && delta > dp(68)) { dismiss(); return true; }
            if (assistant) revealSheet();
            else {
                stack.animate().translationY(0).setDuration(150).start();
                shade.animate().alpha(1).setDuration(150).start();
            }
            if (released && delta < -dp(68)) host.expand();
        }
        return true;
    }

    static View homeBar(HomeActivity home) {
        var context = new android.view.ContextThemeWrapper(home, ChatPalette.theme(home));
        var palette = new ChatPalette(context);
        float density = home.getResources().getDisplayMetrics().density;
        var bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int inset = Math.round(6 * density);
        bar.setPadding(inset, inset, inset, inset);
        var surface = shape(context, ColorUtils.setAlphaComponent(palette.surface, 235), 31);
        surface.setStroke(Math.round(density), ColorUtils.setAlphaComponent(palette.accent, 100));
        bar.setBackground(surface);
        int size = Math.round(48 * density);
        for (var entry : new HomeQuestionActivity.Entry[]{HomeQuestionActivity.Entry.OPTIONS,
                HomeQuestionActivity.Entry.TEXT, HomeQuestionActivity.Entry.MIC, HomeQuestionActivity.Entry.CALL}) {
            View target;
            if (entry == HomeQuestionActivity.Entry.TEXT) {
                var hint = new TextView(context);
                hint.setText(R.string.dragon_ask);
                hint.setTextSize(18);
                hint.setTextColor(palette.muted);
                hint.setSingleLine();
                hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
                hint.setGravity(Gravity.CENTER_VERTICAL);
                bar.addView(hint, new LinearLayout.LayoutParams(0, size, 1));
                target = hint;
            } else {
                var icon = new Icon(context, palette);
                if (entry == HomeQuestionActivity.Entry.OPTIONS) icon.show(PLUS, R.string.dragon_add, false);
                else if (entry == HomeQuestionActivity.Entry.MIC) icon.show(MIC, R.string.dragon_mic, false);
                else icon.show(WAVE, R.string.dragon_call, true);
                bar.addView(icon, size, size);
                target = icon;
            }
            target.setOnClickListener(view -> HomeQuestionActivity.open(home, entry));
        }
        return bar;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        var layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private TextView label(String value, int size, int color) {
        var text = new TextView(host);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setTextColor(color);
        text.setTextSize(size);
        text.setText(value);
        return text;
    }
    private GradientDrawable shape(int color, int radius) {
        return shape(host, color, radius);
    }
    private static GradientDrawable shape(Context context, int color, int radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius * context.getResources().getDisplayMetrics().density);
        return shape;
    }
    private Icon icon(ViewGroup parent, String path, int label, Runnable click) {
        Icon button = new Icon(host, palette);
        button.show(path, label, false);
        button.setOnClickListener(view -> click.run());
        parent.addView(button, dp(48), dp(48));
        return button;
    }
    private static final class Icon extends androidx.appcompat.widget.AppCompatImageButton {
        private final ChatPalette palette;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Path path;
        private String symbol;
        private boolean filled, secondary;
        Icon(Context context, ChatPalette palette) { super(context); this.palette = palette; }
        void show(String source, int label, boolean accent) {
            setContentDescription(getContext().getString(label));
            if (symbol == source && filled == accent) return;
            symbol = source;
            filled = accent;
            path = PathParser.createPathFromPathData(source);
            secondary = source == COPY || source == READ;
            paint.setColor(secondary ? ColorUtils.setAlphaComponent(palette.muted, 185)
                    : accent ? palette.onAccent : palette.accent);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(1.95f);
            paint.setStyle(source == STOP ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
            int ripple = ColorUtils.setAlphaComponent(accent ? palette.onAccent : palette.accent, 64);
            setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), accent ? shape(getContext(), palette.accent, 24) : null, shape(getContext(), palette.text, 24)));
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            int saved = canvas.save();
            float scale = Math.min(getWidth(), getHeight()) / 48f * (secondary ? 20f / 24f : 1f);
            canvas.translate(getWidth() / 2f - 12 * scale, getHeight() / 2f - 12 * scale);
            canvas.scale(scale, scale);
            canvas.drawPath(path, paint);
            canvas.restoreToCount(saved);
        }
    }
}
