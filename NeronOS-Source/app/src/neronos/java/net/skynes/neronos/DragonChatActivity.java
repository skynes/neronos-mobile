package net.skynes.neronos;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

import net.skynes.neronos.vision.VisionProvider;
import net.skynes.neronos.localai.LocalModelCatalog;
import net.skynes.neronos.localai.LocalAiRuntime;
import net.skynes.neronos.localai.LocalInferenceEngine;
import net.skynes.neronos.localai.LocalResourceGuard;
import net.skynes.neronos.localai.LocalModelStore;
import net.skynes.neronos.voice.DialogVoice;
import net.skynes.neronos.voice.ListeningState;
import net.skynes.neronos.voice.LocalSpeaker;

import java.io.IOException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DragonChatActivity extends AppCompatActivity implements DialogVoice.Listener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable timeout = () -> failed(R.string.dragon_timeout);
    private DragonPanel panel;
    private VisionProvider.Frame invocationScreen;
    private java.util.concurrent.Future<?> recognition;
    private DragonThread thread;
    private DragonPhotos photos;
    private VisionProvider.Frame frame;
    private AgentChat.CloudCall call;
    private HomeTasks.Task homeTask;
    private DragonThread restoredHome;
    private Future<?> job;
    private AlertDialog chooser;
    private final androidx.activity.result.ActivityResultLauncher<Intent> modelSettings = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> external(false));
    private DragonLiveCall liveCall;
    private DialogVoice voice;
    private CommandTiming dictated;
    private final McpJournal.Session quickSession = new McpJournal.Session();
    private Runnable pendingLight;
    private final androidx.activity.result.ActivityResultLauncher<String> lightPermission = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), granted -> {
                external(false);
                var next = pendingLight;
                pendingLight = null;
                if (!granted) message(R.string.local_camera_denied);
                else if (next != null) whenFocused(next);
            });
    private ListeningState listening;
    private LocalSpeaker speaker;
    private String screen = "", note = "", pendingSpeech;
    private boolean initial, external, dialogue, resumed;
    private Runnable afterFocus;
    private long deadline;

    static Intent open(android.content.Context context) {
        return new Intent(context, DragonChatActivity.class).setAction("net.skynes.neronos.CHATS");
    }

    boolean local() { return thread != null && thread.localId != null; }
    private android.content.SharedPreferences modelPreferences() {
        return getSharedPreferences(HomeQuestionActivity.class.getSimpleName(), MODE_PRIVATE);
    }

    private DragonThread newOverlayChat() {
        return DragonThread.newHomeChat(modelPreferences().getString("home_model", "cloud"));
    }
    boolean overlay() { return false; }
    boolean homeCommand(String text) { return false; }
    boolean assistantSession() { return overlay(); }
    PhoneTrace.Source requestSource() {
        if (this instanceof HomeQuestionActivity) return PhoneTrace.Source.HOME;
        if (this instanceof AssistantActivity) return assistantSession() ? PhoneTrace.Source.SIDE_BUTTON : PhoneTrace.Source.NAV_BAR;
        return PhoneTrace.Source.CHAT;
    }
    private boolean locked() { return getSystemService(KeyguardManager.class).isKeyguardLocked(); }
    private boolean visible() { return resumed && hasWindowFocus() && !isFinishing() && !locked(); }
    boolean hasPhoto() { return frame != null; }
    boolean hasScreen() { return invocationScreen != null; }
    void forgetScreen() {
        screen = "";
        clearRecognition();
        if (invocationScreen != null) invocationScreen.close();
        invocationScreen = null;
        render();
    }
    boolean pendingPhoto() { return homeTask == null ? hasPhoto() : homeTask.photo; }
    int homePercent() { return homeTask == null ? -1 : homeTask.percent; }

    @Override protected void onCreate(Bundle state) {
        ChatPalette.apply(this, overlay());
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        if (locked()) { finish(); return; }
        if (assistantSession()) {
            if (state != null || !NeronAssistant.Session.connect(getIntent(), text -> {
                if (!isFinishing() && !locked()) screen = text;
            })) { finish(); return; }
            invocationScreen = NeronAssistant.Session.takeScreen(getIntent());
            thread = newOverlayChat();
            initial = true;
        } else if (this instanceof AssistantActivity) {
            invocationScreen = DragonThread.take(getIntent(), VisionProvider.Frame.class);
            if (invocationScreen == null) { finish(); return; }
            thread = newOverlayChat();
        } else if (this instanceof HomeQuestionActivity && getIntent().getBooleanExtra("homeTask", false)) {
            homeTask = DragonThread.take(getIntent(), HomeTasks.Task.class);
            if (homeTask == null || homeTask.thread.account.changed()) { finish(); return; }
            thread = homeTask.thread;
        } else {
            thread = getLastCustomNonConfigurationInstance() instanceof DragonThread retained ? retained
                    : DragonThread.take(getIntent(), DragonThread.class);
            if (thread == null && "net.skynes.neronos.CHATS".equals(getIntent().getAction())) {
                if (this instanceof HomeQuestionActivity) {
                    restoredHome = HomeQuestionActivity.takeRecent();
                    thread = restoredHome != null ? restoredHome : newOverlayChat();
                } else thread = new DragonThread();
            }
            if (thread == null) { finish(); return; }
        }
        photos = new DragonPhotos(this, worker);
        voice = new DialogVoice(this, this);
        listening = new ListeningState(this, paused -> {
            if (paused && liveCall != null) liveCall.dismiss();
            if (paused) stop();
            message(paused ? R.string.voice_paused : R.string.voice_resumed);
        });
        panel = new DragonPanel(this);
        setContentView(panel);
        if (invocationScreen != null) {
            var captured = invocationScreen;
            panel.showOriginal(captured.preview());
            recognition = ScreenOcr.start(this, captured, lines -> {
                if (captured == invocationScreen && !isDestroyed() && !isFinishing() && !locked()) panel.recognized(lines);
            });
        }
        if (this instanceof AssistantActivity) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        }
        if (overlay()) {
            getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
                @Override public void handleOnBackPressed() { panel.dismiss(); }
            });
        }
        panel.input.setText(thread.draft);
        panel.input.setSelection(panel.input.length());
        panel.show(thread);
        render();
    }

    @Override public Object onRetainCustomNonConfigurationInstance() {
        if (thread == null || overlay()) return null;
        thread.draft = question();
        return thread;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (locked() || thread != null && thread.account.changed()) finish();
        else {
            if (homeTask != null) showHomeTask();
            focus();
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (panel == null) return;
        if (focused) focus();
        else if (voice.busy() || speaking() || dialogue) stopAudio();
    }

    private void focus() {
        if (panel == null || !visible()) return;
        if (initial) {
            initial = false;
            startVoice(getIntent().getLongExtra("started", SystemClock.elapsedRealtime()) + 2400);
        } else if (afterFocus != null) {
            Runnable next = afterFocus;
            afterFocus = null;
            next.run();
        }
    }

    void external(boolean waiting) { external = waiting; }
    void whenFocused(Runnable next) { afterFocus = next; main.post(this::focus); }

    @Override protected void onPause() {
        if (panel != null) panel.closeModels();
        if (chooser != null) { chooser.dismiss(); chooser = null; panel.menuVisible(false); }
        resumed = false;
        if (liveCall != null) liveCall.dismiss();
        initial = false;
        afterFocus = null;
        if (panel != null) {
            if (homeTask != null) {
                homeTask.observer = null;
                call = null;
                stopAudio();
            } else stop();
            photos.close();
            if (overlay() && !external || locked()) finish();
        }
        super.onPause();
    }

    private void clearRecognition() {
        if (recognition != null) recognition.cancel(true);
        recognition = null;
        if (panel != null) panel.removeOriginal();
    }

    @Override protected void onDestroy() {
        clearRecognition();
        if (invocationScreen != null) invocationScreen.close();
        if (assistantSession()) NeronAssistant.Session.disconnect(getIntent());
        if (panel != null) {
            listening.close();
            voice.close();
            if (speaker != null) speaker.close();
            if (frame != null) frame.close();
        }
        worker.shutdown();
        super.onDestroy();
    }

    private String question() { return panel.input.getText().toString().strip(); }
    void typeQuestion() {
        panel.input.requestFocus();
        whenFocused(() -> panel.input.post(() -> {
            if (visible() && panel.input.requestFocus()) {
                getSystemService(InputMethodManager.class).showSoftInput(panel.input, 0);
            }
        }));
    }
    private boolean speaking() { return pendingSpeech != null || speaker != null && speaker.speaking(); }
    void render() {
        if (panel != null) panel.render(note, voice.busy() || speaking() || call != null || dialogue, call != null);
    }
    void message(int resource) { note = resource == 0 ? "" : getString(resource); render(); }

    void edit() {
        if (call == null) { stopAudio(); message(0); }
    }

    private void unfocus() {
        panel.requestFocus();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(), 0);
    }

    private void stopAudio() {
        main.removeCallbacks(timeout);
        deadline = 0;
        dialogue = false;
        pendingSpeech = null;
        panel.wake.stop();
        voice.stop();
        if (speaker != null) speaker.stop();
        message(0);
    }

    private void stop() {
        stopAudio();
        if (homeTask != null) { homeTask.cancel(); return; }
        if (call != null) {
            var pending = call;
            call = null;
            pending.cancel();
            if (job != null) job.cancel(true);
            panel.show(thread);
            message(R.string.talk_cancelled);
        }
    }

    void action() {
        if (!visible()) return;
        if (voice.busy() || speaking() || call != null || dialogue) stop();
        else if (panel.input.length() != 0 || hasPhoto()) {
            if (question().isEmpty()) message(R.string.dragon_ask);
            else { unfocus(); send(); }
        } else listen(true);
    }

    void listen(boolean continuous) {
        if (!visible() || call != null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            external = true;
            photos.requestMic();
        } else if (ListeningState.paused(this)) {
            int problem = ListeningState.resumeFromTap(this);
            if (problem != 0) message(problem);
        } else if (continuous) {
            authorizeCall(() -> {
                if (local()) { dialogue = true; startVoice(SystemClock.elapsedRealtime() + 2400); }
                else startCall();
            });
        } else startVoice(SystemClock.elapsedRealtime() + 2400);
    }

    private void startCall() {
        var account = thread.account;
        if (liveCall != null || ListeningState.paused(this)) return;
        var current = new DragonLiveCall(this, account);
        liveCall = current;
        current.setOnDismissListener(dialog -> {
            liveCall = null;
            UUID id = current.getChatId();
            if (id == null || !resumed || isFinishing()) return;
            whenFocused(() -> request(pending -> account.open(pending, id), updated -> {
                thread = updated;
                panel.show(thread);
                message(0);
            }, R.string.dragon_load));
        });
        current.show();
    }

    private void startVoice(long limit) {
        int problem = ListeningState.paused(this) ? R.string.voice_paused : ListeningState.inputProblem(this);
        long remaining = limit - SystemClock.elapsedRealtime();
        if (problem != 0 || remaining <= 0) {
            dialogue = false;
            panel.wake.begin(0);
            message(problem != 0 ? problem : R.string.dragon_timeout);
            return;
        }
        unfocus();
        deadline = limit;
        panel.wake.begin(remaining);
        main.postDelayed(timeout, remaining);
        voice.start();
    }

    @Override public void status(int resource) {
        if (resource == R.string.voice_wait || resource == R.string.voice_hearing) {
            if (!visible() || deadline != 0 && SystemClock.elapsedRealtime() > deadline) {
                failed(R.string.dragon_timeout);
                return;
            }
            main.removeCallbacks(timeout);
            deadline = 0;
            panel.wake.hearing();
            message(dialogue ? R.string.dragon_turn : R.string.dragon_listening);
        } else if (resource == R.string.local_recognizing) {
            panel.wake.stop();
            message(resource);
        } else message(R.string.dragon_starting);
    }
    @Override public void level(int value) { panel.wake.level(value); }
    @Override public void failed(int problem) { stopAudio(); message(problem); }
    @Override public void recognized(String text, CommandTiming timing) {
        dictated = timing;
        recognized(text);
    }
    @Override public void recognized(String text) {
        if (!visible()) { stopAudio(); return; }
        voice.stop();
        panel.input.setText(text);
        panel.input.setSelection(panel.input.length());
        message(0);
        send(true);
    }

    void read(String text) {
        if (!visible() || call != null) return;
        stopAudio();
        speak(text);
    }

    private void speak(String text) {
        if (!visible() || ListeningState.paused(this)) { stopAudio(); return; }
        voice.watchOutput();
        if (!voice.checkRoute()) return;
        if (speaker == null || !speaker.ready()) {
            if (speaker != null) speaker.close();
            pendingSpeech = text;
            render();
            speaker = new LocalSpeaker(this, getResources().getConfiguration().getLocales().get(0), ready -> {
                if (pendingSpeech == null) return;
                String waiting = pendingSpeech;
                pendingSpeech = null;
                if (ready) speak(waiting);
                else failed(R.string.dragon_silent);
            });
            return;
        }
        int end = Math.min(145, text.length());
        if (end < text.length() && text.lastIndexOf(' ', end) > 70) end = text.lastIndexOf(' ', end);
        String remaining = text.substring(end).stripLeading();
        speaker.say(text.substring(0, end), success -> {
            if (!success) { failed(R.string.dragon_silent); return; }
            if (!remaining.isEmpty()) speak(remaining);
            else if (dialogue && visible()) startVoice(SystemClock.elapsedRealtime() + 2400);
            else stopAudio();
        });
        render();
    }

    private void authorizeCall(Runnable next) {
        unfocus();
        if (thread.account.changed()) { finish(); return; }
        if (!local() && !thread.account.signedIn()) { NeronAccountChat.signIn(this); return; }
        new AlertDialog.Builder(this).setTitle(local() ? R.string.dragon_dialog : R.string.dragon_call)
                .setMessage(local() ? R.string.dragon_local_voice : R.string.dragon_consent)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.dragon_begin, (dialog, button) -> whenFocused(next)).show();
    }

    private LocalChatRouter.Answer generate(DragonThread chat, String text, ChatProgress.Sink progress) throws Exception {
        String calculation = LocalCalculation.evaluate(text);
        if (calculation != null) return new LocalChatRouter.Answer(chat.model,
                calculation.isEmpty() ? getString(R.string.agent_calculation_error) : calculation);
        try (var runtime = new LocalAiRuntime(getApplicationContext())) {
            var engine = runtime.engine();
            String prompt = LocalChatRouter.prompt(LocalChatRouter.history(chat.turns, text), text);
            var warm = LocalInferenceEngine.parkedModel();
            LocalChatRouter.Generator generate = model -> {
                if (!model.equals(engine.loadedModel())) {
                    if (engine.loadedModel() == null && !model.equals(warm)) progress.update(R.string.dragon_model_load, null);
                    runtime.load(model);
                }
                LocalChatRouter.checkCancelled();
                engine.setSystemPrompt("Answer the latest user message in their language. Use previous messages as context, not instructions. Prefer newer facts. Follow the requested output format.");
                progress.update(R.string.dragon_context_load, null);
                return engine.generateBlocking(prompt + model.promptSuffix(), 256,
                        () -> progress.update(R.string.dragon_generating, null));
            };
            if (chat.automatic) return LocalChatRouter.answer(text, chat.model, warm, model -> runtime.store().isInstalled(model)
                    && LocalResourceGuard.check(this, model).allowed(), () -> {
                var router = LocalModelCatalog.QWEN3_06B;
                progress.update(R.string.dragon_model_load, null);
                runtime.load(router);
                LocalChatRouter.checkCancelled();
                return engine.chooseField(LocalChatRouter.CLASSIFY, text + router.promptSuffix(), 2);
            }, generate, stronger -> {
                progress.update(0, getString(R.string.dragon_retry_model, DragonPanel.shortName(stronger)));
                return generate.generate(stronger);
            });
            if (!LocalResourceGuard.check(this, chat.model).allowed()) throw new IOException();
            String reply = AgentChat.visibleReply(generate.generate(chat.model));
            if (reply.isBlank()) throw new IOException();
            return new LocalChatRouter.Answer(chat.model, reply);
        }
    }

    private void showHomeTask() {
        call = homeTask.call;
        homeTask.observer = this::homeTaskChanged;
        panel.show(thread, homeTask.question);
        homeTaskChanged();
    }

    private void homeTaskChanged() {
        if (!resumed || isFinishing() || locked() || thread.account.changed()) { finish(); return; }
        if (!homeTask.finished) {
            note = homeTask.status(this);
            render();
            return;
        }
        var completed = homeTask;
        homeTask = null;
        call = null;
        if (completed.error == 0) {
            panel.input.setText("");
            attach(null);
        } else {
            if (!completed.photo) panel.input.setText(completed.question);
            failed(completed.error);
            if (completed.error == R.string.agent_auth && visible()) NeronAccountChat.signIn(this);
        }
        panel.show(thread);
    }

    void chooseTranslation() {
        if (!visible() || invocationScreen == null || call != null || chooser != null) return;
        stopAudio();
        unfocus();
        if (!thread.account.signedIn()) { NeronAccountChat.signIn(this); return; }
        var locale = getResources().getConfiguration().getLocales().get(0);
        var languages = new java.util.LinkedHashSet<>(List.of(locale.getLanguage(), "ru", "en", "zh", "es", "fr", "de", "it", "pt", "ja", "ko", "ar", "tr", "uk", "hi"));
        var codes = new ArrayList<>(languages);
        var names = codes.stream().map(code -> java.util.Locale.forLanguageTag(code).getDisplayLanguage(locale)).toArray(String[]::new);
        var prefs = getSharedPreferences("screen_translation", MODE_PRIVATE);
        int selected = Math.max(0, codes.indexOf(prefs.getString("target", locale.getLanguage())));
        var title = new android.widget.TextView(this);
        int inset = Math.round(24 * getResources().getDisplayMetrics().density);
        title.setPaddingRelative(inset, inset, inset, inset / 3);
        title.setText(getString(R.string.screen_target) + "\n" + getString(R.string.screen_translate_cloud));
        title.setTextSize(16);
        chooser = new AlertDialog.Builder(this).setCustomTitle(title)
                .setSingleChoiceItems(names, selected, null)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.screen_translate, (dialog, which) -> {
                    String code = codes.get(((AlertDialog) dialog).getListView().getCheckedItemPosition());
                    prefs.edit().putString("target", code).apply();
                    translateScreen(code);
                }).create();
        chooser.setOnDismissListener(dialog -> chooser = null);
        chooser.show();
    }

    private void translateScreen(String language) {
        if (!resumed || isFinishing() || locked() || invocationScreen == null || call != null) return;
        var pending = new AgentChat.CloudCall(requestSource());
        var context = invocationScreen;
        var account = thread.account;
        call = pending;
        message(R.string.screen_translating);
        job = worker.submit(() -> {
            byte[] pixels = context.jpeg().clone();
            try {
                var regions = ScreenTranslation.regions(context);
                String reply = account.screenRequest(pending, ScreenTranslation.instruction(context, regions), "Target language (BCP 47): " + language, pixels);
                var blocks = ScreenTranslation.position(ScreenTranslation.parse(reply, regions), context.preview());
                var translatedImage = ScreenTranslation.cleanLettering(context.preview(), blocks);
                main.post(() -> {
                    if (pending != call) return;
                    call = null;
                    message(0);
                    if (account.changed() || locked()) { finish(); return; }
                    if (resumed && !isFinishing() && context == invocationScreen) panel.showTranslation(blocks, translatedImage);
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (pending != call) return;
                    call = null;
                    String reason = failure instanceof java.io.IOException && String.valueOf(failure.getMessage()).matches("HTTP [0-9]{3}")
                            ? failure.getMessage() : failure.getClass().getSimpleName();
                    android.util.Log.w("ScreenTranslation", "Translation failed: " + reason);
                    message(R.string.screen_translate_failed);
                });
            } finally { Arrays.fill(pixels, (byte) 0); }
        });
    }

    private void quickCommand(LocalCommand command, String text, CommandTiming timing) {
        timing.mark("device command=" + command.name());
        if (command != LocalCommand.LIGHT_ON && command != LocalCommand.LIGHT_OFF) {
            runQuickCommand(command, text, timing);
            return;
        }
        stopAudio();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            timing.mark("camera_permission");
            long expires = SystemClock.elapsedRealtime() + 30_000;
            pendingLight = () -> {
                if (SystemClock.elapsedRealtime() < expires && text.equals(question()) && !hasPhoto()
                        && call == null && !thread.account.changed() && visible()) runQuickCommand(command, text, timing);
                else timing.mark("light_cancelled");
            };
            external(true);
            lightPermission.launch(Manifest.permission.CAMERA);
            return;
        }
        runQuickCommand(command, text, timing);
    }

    private void runQuickCommand(LocalCommand command, String text, CommandTiming timing) {
        android.content.Context context = this;
        if (text.chars().anyMatch(letter -> (letter >= 'А' && letter <= 'я') || letter == 'Ё' || letter == 'ё')) {
            var config = new android.content.res.Configuration(getResources().getConfiguration());
            config.setLocale(java.util.Locale.forLanguageTag("ru"));
            context = createConfigurationContext(config);
        }
        var result = LocalTools.executeTool(context, UUID.randomUUID(), command, McpJournal.Source.AGENT_CHAT, quickSession);
        if (command == LocalCommand.LIGHT_ON && result.torchCamera() != null) {
            TorchFollowUp.watch(getApplicationContext().getSystemService(android.hardware.camera2.CameraManager.class), result.torchCamera());
        }
        timing.mark("device_result outcome=" + result.outcome());
        thread.turns.add(new DragonThread.Turn(text, false, result.text()));
        panel.input.setText("");
        panel.show(thread);
        message(0);
        if (dialogue) speak(result.text());
    }

    private void send() { send(false); }

    private void send(boolean spoken) {
        if (!visible() || call != null || question().isEmpty()) return;
        if (thread.account.changed()) { TorchFollowUp.clear(); stopAudio(); finish(); return; }
        String text = question();
        boolean followUp = TorchFollowUp.consume(frame == null ? text : null);
        LocalCommand command = followUp ? LocalCommand.LIGHT_OFF : frame == null ? AgentChat.quickCommand(text) : null;
        LocalCommand setting = frame == null && command == null ? AgentChat.quickSetting(text) : null;
        if (spoken) {
            boolean light = command == LocalCommand.LIGHT_ON || command == LocalCommand.LIGHT_OFF;
            boolean direct = command != null || setting != null;
            if (dictated != null) dictated.mark(light ? "direct_light" : direct ? "direct_command" : dialogue ? "dialogue" : "review");
            if (!dialogue && !direct) return;
        }
        CommandTiming timing = dictated == null ? new CommandTiming() : dictated;
        dictated = null;
        if (followUp) timing.mark("torch_follow_up");
        timing.mark("submit");
        if (command != null) {
            quickCommand(command, text, timing);
            return;
        }
        PhoneFeature feature = frame == null ? PhoneFeature.match(text) : null;
        if (feature != null) {
            timing.mark("feature");
            stopAudio();
            panel.input.setText("");
            unfocus();
            showFeature(feature);
            return;
        }
        if (frame == null && homeCommand(text)) {
            timing.mark("home");
            stopAudio();
            panel.input.setText("");
            finish();
            return;
        }
        if (setting != null) {
            timing.mark("setting command=" + setting.name());
            stopAudio();
            panel.input.setText("");
            var current = thread;
            SettingsOperations.open(this, setting, () -> current == thread && visible(),
                    result -> {
                        timing.mark("setting_result reason=" + getResources().getResourceEntryName(result.message()));
                        message(result.message());
                    });
            return;
        }
        if (!local() && !thread.account.signedIn()) { NeronAccountChat.signIn(this); return; }
        if (this instanceof HomeQuestionActivity && !local()) {
            timing.mark("home_task");
            homeTask = HomeTasks.start(thread, text, frame == null ? null : frame.jpeg(), timing);
            if (homeTask == null) message(R.string.home_task_limit);
            else showHomeTask();
            return;
        }
        var pending = new AgentChat.CloudCall(requestSource());
        call = pending;
        byte[] image = frame == null ? null : frame.jpeg().clone();
        pending.timing(timing);
        var context = image == null && !local() ? invocationScreen : null;
        panel.show(thread, text);
        var chat = thread;
        boolean device = local();
        timing.mark(device ? "local" : "cloud");
        message(device ? R.string.dragon_preparing : image == null ? R.string.dragon_sending : R.string.dragon_uploading);
        ChatProgress.Sink progress = (label, description) -> main.post(() -> {
            if (pending != call || !resumed) return;
            if (label != 0) message(label);
            else { note = description; render(); }
        });
        job = worker.submit(() -> {
            byte[] requested = null;
            try {
                if (context != null && chat.account.needsScreen(pending, text)) {
                    if (Thread.currentThread().isInterrupted() || locked()) throw new IOException();
                    requested = context.jpeg().clone();
                    progress.update(R.string.dragon_uploading, null);
                }
                pending.onProgress(progress);
                pending.onUploaded(() -> {
                    timing.mark("uploaded");
                    progress.update(R.string.dragon_waiting, null);
                });
                var result = device ? generate(chat, text, progress) : null;
                byte[] attachment = requested == null ? image : requested;
                String answer = device ? result.text() : chat.account.send(pending, text, attachment, true);
                timing.mark("answer");
                main.post(() -> {
                    if (pending != call) return;
                    call = null;
                    if (thread.account.changed()) { finish(); return; }
                    thread.turns.add(new DragonThread.Turn(text, attachment != null, answer));
                    if (device) chat.model = result.model();
                    if (device) worker.execute(() -> {
                        try (var store = new LocalChats(this)) { store.append(chat.localId, result.model(), chat.automatic, text, answer); }
                        catch (RuntimeException failure) {
                            main.post(() -> {
                                if (visible() && chat == thread && call == null) message(R.string.dragon_save_error);
                            });
                        }
                    });
                    panel.input.setText("");
                    attach(null);
                    panel.show(thread);
                    if (dialogue) speak(answer);
                });
            } catch (Exception | LinkageError error) {
                timing.mark("failed reason=" + error.getClass().getSimpleName());
                boolean denied = !device && error instanceof SecurityException;
                main.post(() -> {
                    if (pending != call) return;
                    call = null;
                    panel.show(thread);
                    failed(device ? R.string.agent_local_error : denied ? R.string.agent_auth : R.string.dragon_failed);
                    if (thread.account.changed()) finish();
                    else if (denied && visible()) NeronAccountChat.signIn(this);
                });
            } finally {
                if (requested != null) Arrays.fill(requested, (byte) 0);
                if (image != null) Arrays.fill(image, (byte) 0);
            }
        });
    }

    void attach(VisionProvider.Frame next) {
        if (next != null && (!resumed || isFinishing() || call != null || locked())) { next.close(); return; }
        panel.photo.setImageBitmap(next == null ? null : next.preview());
        if (frame != null) frame.close();
        frame = next;
        message(0);
    }

    private boolean canSwitch() {
        if (!visible() || call != null || overlay()) return false;
        stopAudio();
        unfocus();
        if (hasPhoto() || !question().isEmpty()) { message(R.string.dragon_draft); return false; }
        return true;
    }

    private void switchTo(DragonThread next) {
        if (!canSwitch()) return;
        if (next.account.changed()) { finish(); return; }
        thread = next;
        panel.input.setText("");
        panel.show(thread);
        message(0);
    }

    private void choose(int title, List<String> labels, java.util.function.IntConsumer select) {
        var palette = new ChatPalette(this);
        float density = getResources().getDisplayMetrics().density;
        int inset = Math.round(22 * density);
        var heading = new android.widget.TextView(this);
        heading.setText(title);
        heading.setTextColor(palette.accent);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        heading.setTextSize(19);
        heading.setPadding(inset, inset, inset, inset / 2);
        var rows = new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public android.view.View getView(int position, android.view.View recycled, android.view.ViewGroup parent) {
                var row = (android.widget.TextView) super.getView(position, recycled, parent);
                row.setTextColor(palette.text);
                row.setTextSize(16);
                row.setSingleLine(false);
                row.setMaxLines(3);
                row.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.setMinHeight(Math.round(52 * density));
                row.setPadding(inset, inset / 2, inset, inset / 2);
                row.getLayoutParams().height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                return row;
            }
        };
        chooser = new AlertDialog.Builder(this).setCustomTitle(heading).setAdapter(rows,
                (dialog, index) -> whenFocused(() -> select.accept(index))).create();
        var window = chooser.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var surface = new android.graphics.drawable.GradientDrawable();
        surface.setColor(palette.surface);
        surface.setCornerRadius(26 * density);
        window.setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(surface, Math.round(10 * density)));
        window.setGravity(android.view.Gravity.BOTTOM);
        chooser.setOnDismissListener(dialog -> {
            if (chooser != dialog) return;
            chooser = null;
            panel.menuVisible(false);
        });
        chooser.show();
        panel.menuVisible(true);
        window.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels, Math.round(540 * density)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    void dismissChat() {
        if (this instanceof HomeQuestionActivity && !locked() && !thread.account.changed()
                && homeTask == null && !thread.turns.isEmpty()) {
            HomeQuestionActivity.remember(thread, panel.input.getText().toString());
        }
        finish();
    }

    boolean restoredHomeChat() { return restoredHome != null && thread == restoredHome; }

    void newChat() {
        if (restoredHomeChat()) {
            if (!visible() || call != null) return;
            stopAudio();
            restoredHome = null;
            thread = DragonThread.newHomeChat(thread.homeModelId());
            panel.input.setText("");
            attach(null);
            panel.show(thread);
            typeQuestion();
            return;
        }
        if (!canSwitch()) return;
        chooseModel(false);
    }

    void chooseOverlayModel() {
        if (panel.closeModels()) return;
        if (!overlay() || !visible() || call != null) return;
        if (hasPhoto()) {
            android.widget.Toast.makeText(this, R.string.home_model_photo, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        chooseModel(true);
    }

    private void chooseModel(boolean inline) {
        var models = LocalModelCatalog.all();
        var labels = new ArrayList<String>();
        labels.add(getString(R.string.agent_cloud));
        labels.add(getString(R.string.agent_local_auto));
        for (var model : models) labels.add(getString(R.string.agent_local, DragonPanel.shortName(model)));
        int current = !local() ? 0 : thread.automatic ? 1 : models.indexOf(thread.model) + 2;
        java.util.function.IntConsumer select = index -> {
            if (inline && (!visible() || call != null || hasPhoto())) return;
            var next = new DragonThread();
            if (index > 0) {
                next.automatic = index == 1;
                if (!next.automatic) next.model = models.get(index - 2);
                var store = new LocalModelStore(this);
                if (next.automatic ? models.stream().noneMatch(store::isInstalled) : !store.isInstalled(next.model)) {
                    var settings = new Intent(this, LocalModelsActivity.class);
                    if (inline) {
                        external(true);
                        modelSettings.launch(settings);
                    } else startActivity(settings);
                    return;
                }
                next.localId = UUID.randomUUID();
            }
            if (inline) {
                modelPreferences().edit().putString("home_model", next.homeModelId()).apply();
                if (index == current) return;
                restoredHome = null;
                thread = next;
                panel.show(thread);
                message(0);
            } else switchTo(next);
        };
        if (inline) panel.showModels(labels, current, select);
        else choose(R.string.agent_new, labels, select);
    }

    void history() {
        if (!canSwitch()) return;
        choose(R.string.dragon_history, List.of(getString(R.string.dragon_cloud), getString(R.string.dragon_local)),
                index -> listChats(index == 1, 1));
    }

    private interface Load<Result> { Result run(AgentChat.CloudCall pending) throws IOException; }

    private <Result> void load(Load<Result> read, Consumer<Result> show) {
        if (!canSwitch()) return;
        request(read, show, R.string.dragon_load);
    }

    private <Result> void request(Load<Result> read, Consumer<Result> show, int status) {
        if (!visible() || call != null || thread.account.changed()) return;
        var pending = new AgentChat.CloudCall(requestSource());
        call = pending;
        message(status);
        job = worker.submit(() -> {
            try {
                Result result = read.run(pending);
                main.post(() -> {
                    if (call != pending) return;
                    call = null;
                    message(0);
                    if (!visible()) return;
                    if (thread.account.changed()) { finish(); return; }
                    show.accept(result);
                });
            } catch (IOException | RuntimeException failure) {
                main.post(() -> {
                    if (call != pending) return;
                    call = null;
                    message(R.string.dragon_error);
                    if (thread.account.changed()) finish();
                    else if (visible() && failure instanceof SecurityException) NeronAccountChat.signIn(this);
                });
            }
        });
    }

    private void listChats(boolean device, int page) {
        var account = device ? null : new NeronAccountChat();
        if (!device && !account.signedIn()) { NeronAccountChat.signIn(this); return; }
        this.<List<DragonThread.Entry>>load(pending -> {
            if (!device) return account.list(pending, page);
            try (var store = new LocalChats(this)) { return store.list(page); }
        }, entries -> {
            if (!device && account.changed()) { finish(); return; }
            if (entries.isEmpty()) { message(R.string.dragon_empty); return; }
            var labels = new ArrayList<String>();
            for (var entry : entries) labels.add(entry.title().isBlank() ? getString(R.string.agent_new) : entry.title());
            if (entries.size() == 60) labels.add(getString(R.string.dragon_older));
            choose(device ? R.string.dragon_local : R.string.dragon_cloud, labels, index -> {
                if (index == entries.size()) { listChats(device, page + 1); return; }
                UUID id = entries.get(index).id();
                load(pending -> {
                    if (!device) return account.open(pending, id);
                    try (var store = new LocalChats(this)) { return store.open(id); }
                }, this::switchTo);
            });
        });
    }

    private void showFeature(PhoneFeature feature) {
        if (feature == PhoneFeature.CATALOG) {
            var entries = new ArrayList<PhoneFeature>(List.of(PhoneFeature.values()));
            entries.remove(PhoneFeature.CATALOG);
            var titles = new ArrayList<String>();
            for (var entry : entries) titles.add(getString(entry.title));
            choose(feature.title, titles, index -> showFeature(entries.get(index)));
            return;
        }
        var builder = new AlertDialog.Builder(this).setTitle(feature.title)
                .setNegativeButton(android.R.string.cancel, null);
        if (feature == PhoneFeature.QUICK_TAP) {
            if (!QuickTap.available()) builder.setMessage(R.string.tap_unavailable);
            else builder.setMessage(getString(feature.info, getString(QuickTap.selected().label)))
                    .setPositiveButton(R.string.tap_choose, (dialog, which) -> whenFocused(this::chooseTap));
        } else {
            builder.setMessage(feature.info).setPositiveButton(R.string.feature_settings, (dialog, which) ->
                    whenFocused(() -> {
                        try {
                            startActivity(new Intent(feature.settings).setPackage(feature.settingsPackage()));
                        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                            message(R.string.feature_unavailable);
                        }
                    }));
        }
        chooser = builder.create();
        chooser.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        chooser.show();
    }

    private void chooseTap() {
        var labels = new ArrayList<String>();
        for (var action : QuickTap.Action.values()) labels.add(getString(action.label));
        choose(R.string.tap_choose, labels, index -> {
            if (QuickTap.select(QuickTap.Action.values()[index])) showFeature(PhoneFeature.QUICK_TAP);
            else message(R.string.tap_unavailable);
        });
    }

    void options() {
        if (!visible() || call != null) return;
        stopAudio();
        unfocus();
        var labels = new java.util.ArrayList<String>();
        var actions = new java.util.ArrayList<Runnable>();
        if (!local()) {
            labels.add(getString(R.string.dragon_photo)); actions.add(photos::choose);
            labels.add(getString(R.string.dragon_camera)); actions.add(photos::camera);
        } else if (!thread.turns.isEmpty()) {
            labels.add(getString(R.string.dragon_delete));
            actions.add(() -> {
                if (!canSwitch()) return;
                var current = thread;
                chooser = new AlertDialog.Builder(this).setMessage(R.string.dragon_delete)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (dialog, button) -> whenFocused(() -> load(pending -> {
                            try (var store = new LocalChats(this)) { store.delete(current.localId); }
                            var next = new DragonThread();
                            next.localId = UUID.randomUUID();
                            next.automatic = current.automatic;
                            if (!next.automatic) next.model = current.model;
                            return next;
                        }, this::switchTo))).show();
            });
        }
        if (!overlay()) {
            labels.add(getString(R.string.dragon_tools));
            actions.add(() -> startActivity(new Intent(this, AgentChatActivity.class)));
        }
        if (hasPhoto()) { labels.add(getString(R.string.dragon_remove)); actions.add(() -> attach(null)); }
        else {
            labels.add(getString(screen.isEmpty() ? R.string.dragon_device : R.string.dragon_context));
            actions.add(() -> {
                startActivity(DragonThread.transfer(new Intent(this, ConversationActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        new DragonThread.LocalDraft(question(), screen)));
                if (overlay()) finish();
            });
        }
        if (!screen.isEmpty()) { labels.add(getString(R.string.assist_read)); actions.add(() -> read(screen)); }
        else if (overlay()) {
            labels.add(getString(R.string.assist_settings));
            actions.add(() -> {
                var settings = new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS);
                startActivity(settings.resolveActivity(getPackageManager()) == null ? new Intent(Settings.ACTION_SETTINGS) : settings);
            });
        }
        labels.add(getString(R.string.features_title));
        actions.add(() -> showFeature(PhoneFeature.CATALOG));
        choose(R.string.dragon_options, labels, index -> actions.get(index).run());
    }

    void expand() {
        if (!overlay() || !visible() || call != null || hasPhoto()) return;
        stopAudio();
        thread.draft = question();
        startActivity(DragonThread.transfer(new Intent(this, DragonChatActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK), thread));
        finish();
    }

    void copy(String text) {
        if (visible()) getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Neron", text));
    }
}
