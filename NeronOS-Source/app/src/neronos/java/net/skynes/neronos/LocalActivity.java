package net.skynes.neronos;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;
import com.f2p.neron.classes.capabilities.PolicyEngine.Source;
import com.f2p.neron.classes.capabilities.PolicyEngine.Step;
import net.skynes.neronos.avatar.AvatarState;
import net.skynes.neronos.localai.LocalAiRuntime;
import net.skynes.neronos.localai.LocalModelPreferences;
import net.skynes.neronos.localai.LocalModelSpec;
import net.skynes.neronos.localai.LocalFactsMemory;
import net.skynes.neronos.avatar.CompanionScene;
import net.skynes.neronos.voice.CaptureMeter;
import net.skynes.neronos.voice.DialogVoice;
import net.skynes.neronos.voice.InputProbe;
import net.skynes.neronos.voice.ListeningState;
import net.skynes.neronos.voice.LocalSpeaker;
import net.skynes.neronos.voice.SpeechVolume;
import net.skynes.neronos.voice.VoiceTurns;
import net.skynes.neronos.voice.VoiceLanguages;
import net.skynes.neronos.voice.VoiceWorker;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static net.skynes.neronos.VoiceCheck.Phase;
import static net.skynes.neronos.TaskJournal.Action;
import static net.skynes.neronos.TaskJournal.Outcome;

/** Foreground decisions only. The internal chat can open one fixed proposal without parameters. */
public final class LocalActivity extends AppCompatActivity {
    private static final String PROPOSE_TORCH = "net.skynes.neronos.PROPOSE_TORCH_ON";
    private TaskJournal journal;
    private TaskQueue queue;
    private boolean showProposal;
    private final ActivityResultLauncher<Intent> history = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    journal.clear();
                    renderEvents();
                }
            });
    private AlertDialog movies;
    private final VoiceWorker voice = new VoiceWorker();
    private final VoiceLanguages languages = new VoiceLanguages(this, this::languageChanged);
    private ListeningState listening;
    private VoiceTurns turns;
    private McpJournal.Session toolSession = new McpJournal.Session();
    private final Runnable sessionTimeout = () -> stop(R.string.voice_timeout);
    private final Runnable nextQuestion = () -> {
        if (turns != null) listen(begin(Action.VOICE));
    };
    private final AudioManager.OnModeChangedListener mode = value -> {
        if (usingVoice() && value != AudioManager.MODE_NORMAL) stop(R.string.voice_call);
    };
    private final AppPicker picker = new AppPicker(this);
    private VoiceCheckPanel panel;
    private VoiceCheck check;
    private OfflineCheck network;
    private TorchCheck torch;
    private Runnable approvalTimeout;
    private Runnable settingReadback;
    private boolean samplePlayed;
    private AudioManager audio;
    private AudioDeviceInfo usb;
    private AudioDeviceInfo selectedInput;
    private boolean inputInitialized;
    private InputProbe.Clip clip;
    private LocalSpeaker speaker;
    private CompanionScene dragon;
    private boolean usesUsb, fromVoice, verified;
    private ScrollView scroll;
    private TextView status, route, transcript, events, speechState, voiceState;
    private Button chooseInput;
    private CheckBox showText, read;
    private EditText input;
    private ProgressBar meter;
    private View[] actions;
    private LocalAiRuntime localAi;
    private LocalFactsMemory localFacts;
    private final ExecutorService localAiWorker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "neron-local-voice-ai");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    private final ActivityResultLauncher<String> microphone = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> permissionResult(granted, R.string.local_mic_denied));
    private final ActivityResultLauncher<String> camera = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> permissionResult(granted, R.string.local_camera_denied));

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { updateInput(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { updateInput(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        journal = new TaskJournal(LocalTurn.newScope(this), SystemClock::elapsedRealtime,
                event -> TaskArchive.record(this, event));
        queue = new TaskQueue(this);
        localAi = new LocalAiRuntime(this);
        localFacts = new LocalFactsMemory(this);
        showProposal = state == null && PROPOSE_TORCH.equals(getIntent().getAction());
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_local);
        findViewById(R.id.local_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        panel = new VoiceCheckPanel(this);
        check = panel.check;
        network = new OfflineCheck(this, this::networkChanged);
        torch = new TorchCheck(getSystemService(CameraManager.class));
        audio = getSystemService(AudioManager.class);
        scroll = findViewById(R.id.local_scroll);
        status = findViewById(R.id.local_status);
        dragon = findViewById(R.id.local_dragon);
        voiceState = findViewById(R.id.voice_state);
        route = findViewById(R.id.local_route);
        chooseInput = findViewById(R.id.local_choose_input);
        chooseInput.setOnClickListener(v -> chooseInput());
        meter = findViewById(R.id.local_meter);
        transcript = findViewById(R.id.local_transcript);
        showText = findViewById(R.id.local_show_text);
        read = findViewById(R.id.local_read);
        SpeechVolume.bind(this);
        speechState = findViewById(R.id.local_speaker);
        input = findViewById(R.id.local_input);
        events = findViewById(R.id.local_events);
        actions = new View[]{findViewById(R.id.local_speak), findViewById(R.id.local_record),
                findViewById(R.id.local_models), findViewById(R.id.local_language),
                findViewById(R.id.local_on), findViewById(R.id.local_off), findViewById(R.id.local_battery),
                findViewById(R.id.local_apps), findViewById(R.id.local_go), input,
                findViewById(R.id.local_time), findViewById(R.id.local_date), findViewById(R.id.local_storage),
                findViewById(R.id.check_open), findViewById(R.id.action_alarm), findViewById(R.id.action_history),
                findViewById(R.id.media_play), findViewById(R.id.media_pause), findViewById(R.id.media_previous),
                findViewById(R.id.media_next), findViewById(R.id.media_radio), findViewById(R.id.media_jazz),
                findViewById(R.id.media_movie), findViewById(R.id.plan_start), findViewById(R.id.voice_start)};

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { back(); }
        });
        findViewById(R.id.local_back).setOnClickListener(v -> back());
        findViewById(R.id.check_open).setOnClickListener(v -> openCheck());
        findViewById(R.id.check_record).setOnClickListener(v -> capture(true));
        findViewById(R.id.check_play).setOnClickListener(v -> play());
        findViewById(R.id.check_camera).setOnClickListener(v -> camera.launch(Manifest.permission.CAMERA));
        findViewById(R.id.check_start).setOnClickListener(v -> startCheck());
        findViewById(R.id.check_pass).setOnClickListener(v -> rate(true));
        findViewById(R.id.check_fail).setOnClickListener(v -> rate(false));
        findViewById(R.id.check_exit).setOnClickListener(v -> back());
        findViewById(R.id.local_stop).setOnClickListener(v -> stop(R.string.local_stopped));
        findViewById(R.id.local_cancel).setOnClickListener(v -> stop(R.string.local_stopped));
        findViewById(R.id.local_erase).setOnClickListener(v -> stop(R.string.local_erased));
        findViewById(R.id.local_speak).setOnClickListener(v -> capture(false));
        findViewById(R.id.local_language).setOnClickListener(view -> languages.show());
        findViewById(R.id.voice_start).setOnClickListener(v -> startConversation());
        findViewById(R.id.voice_pause).setOnClickListener(v -> togglePause());
        findViewById(R.id.local_record).setOnClickListener(v -> capture(true));
        findViewById(R.id.local_play).setOnClickListener(v -> play());
        findViewById(R.id.local_permissions).setOnClickListener(v -> openPermissions());
        findViewById(R.id.local_models).setOnClickListener(v ->
                startActivity(new Intent(this, LocalModelsActivity.class)));
        showText.setOnCheckedChangeListener((button, checked) -> { if (!checked) clearTranscript(); });
        read.setOnCheckedChangeListener((button, checked) -> {
            if (!checked) speaker.stop();
            speechState.setVisibility(checked ? View.VISIBLE : View.GONE);
        });
        findViewById(R.id.local_battery).setOnClickListener(v -> manual(LocalCommand.BATTERY));
        findViewById(R.id.plan_start).setOnClickListener(v -> startPlan());
        findViewById(R.id.local_on).setOnClickListener(v -> manual(LocalCommand.LIGHT_ON));
        findViewById(R.id.local_off).setOnClickListener(v -> manual(LocalCommand.LIGHT_OFF));
        findViewById(R.id.local_apps).setOnClickListener(v -> manual(LocalCommand.APPS));
        findViewById(R.id.local_time).setOnClickListener(v -> manual(LocalCommand.TIME));
        findViewById(R.id.local_date).setOnClickListener(v -> manual(LocalCommand.DATE));
        findViewById(R.id.local_storage).setOnClickListener(v -> manual(LocalCommand.STORAGE));
        findViewById(R.id.action_alarm).setOnClickListener(v -> manual(LocalCommand.ALARM));
        findViewById(R.id.action_history).setOnClickListener(v -> history.launch(new Intent(this, HistoryActivity.class)));
        findViewById(R.id.media_play).setOnClickListener(v -> manual(LocalCommand.PLAY_MUSIC));
        findViewById(R.id.media_pause).setOnClickListener(v -> manual(LocalCommand.PAUSE_MUSIC));
        findViewById(R.id.media_next).setOnClickListener(v -> manual(LocalCommand.NEXT_TRACK));
        findViewById(R.id.media_previous).setOnClickListener(v -> manual(LocalCommand.PREVIOUS_TRACK));
        findViewById(R.id.media_jazz).setOnClickListener(v -> manual(LocalCommand.JAZZ));
        findViewById(R.id.media_radio).setOnClickListener(v -> manual(LocalCommand.RADIO));
        findViewById(R.id.media_movie).setOnClickListener(v -> manual(LocalCommand.MOVIE));
        findViewById(R.id.local_go).setOnClickListener(v -> submit());
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            submit();
            return true;
        });
        speechState.setText(R.string.local_checking_voice);
        Locale ui = getResources().getConfiguration().getLocales().get(0);
        Locale reply = "ru".equals(ui.getLanguage()) ? ui : Locale.ENGLISH;
        speaker = new LocalSpeaker(this, reply, ok -> {
            speechState.setText(ok ? R.string.local_voice_ready : R.string.local_no_voice);
            renderCheck();
        });
        speaker.setPlaybackListener(dragon);
        listening = new ListeningState(this, this::pauseChanged);
        if (check.open()) status.setText(check.phase() == Phase.SETUP
                ? R.string.check_intro : R.string.check_finished);
        if (paused()) status.setText(R.string.voice_paused);
        renderLanguage();
        controls();
    }

    private void languageChanged() {
        voice.cancel();
        input.setText("");
        clearTranscript();
        renderLanguage();
        controls();
    }

    private void renderLanguage() {
        String tag = VoiceLanguages.selected(this);
        ((TextView) findViewById(R.id.local_language)).setText(getString(R.string.local_language) + ": " + languages.label(tag));
        TextView examples = findViewById(R.id.local_examples);
        boolean russian = tag.equals("ru");
        examples.setText(russian ? getString(R.string.local_examples) : String.join(" · ", CommandPhrases.examples(tag)));
        for (int id : new int[]{R.id.voice_start, R.id.voice_hint, R.id.check_open}) {
            findViewById(id).setVisibility(russian ? View.VISIBLE : View.GONE);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        loadPlanStatus();
        if (check.open()) network.listen();
        audio.registerAudioDeviceCallback(devices, null);
        audio.addOnModeChangedListener(getMainExecutor(), mode);
        updateInput();
        if (settingReadback != null) settingReadback.run();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && showProposal) {
            showProposal = false;
            if (!check.open() && !busy()) dispatch(begin(Action.WEB), LocalCommand.LIGHT_ON, false);
        }
        // Our own chooser takes window focus while the user hears "Choose an app".
        // It can only open after recording and decoding have both finished.
        if (!focused && speaker != null && !picker.showing() && (movies == null || !movies.isShowing())) leave();
    }

    @Override protected void onPause() {
        languages.cancel();
        showProposal = false;
        if (settingReadback != null) status.removeCallbacks(settingReadback);
        leave();
        picker.dismiss();
        if (movies != null) movies.dismiss();
        movies = null;
        audio.unregisterAudioDeviceCallback(devices);
        audio.removeOnModeChangedListener(mode);
        network.close();
        voice.cancel();
        if (localAi != null) localAi.engine().park();
        super.onPause();
    }

    @Override protected void onDestroy() {
        languages.close();
        listening.close();
        endConversation();
        clearApproval();
        torch.close();
        picker.close();
        speaker.close();
        voice.close();
        localAiWorker.shutdownNow();
        if (localAi != null) localAi.close();
        super.onDestroy();
    }

    private void leave() {
        if (busy() || clip != null || check.running()) {
            stop(R.string.local_stopped, VoiceCheck.Result.BACKGROUND);
        }
        speaker.stop();
        input.setText("");
        clearTranscript();
    }

    private void updateInput() {
        AudioDeviceInfo foundUsb = InputProbe.firstUsb(audio);
        AudioDeviceInfo system = InputProbe.firstSystem(audio);
        if (!inputInitialized) {
            selectedInput = system;
            inputInitialized = true;
        }
        boolean selectedGone = selectedInput != null && !InputProbe.present(audio, selectedInput);
        if (selectedGone) {
            boolean wasUsb = InputProbe.isUsb(selectedInput);
            selectedInput = system;
            verified = false;
            samplePlayed = false;
            if (usingVoice() && wasUsb) {
                stop(R.string.local_input_changed, VoiceCheck.Result.USB_CHANGED);
            }
        }
        usb = foundUsb;
        renderRoute();
        renderCheck();
    }

    private void renderRoute() {
        if (InputProbe.isUsb(selectedInput)) {
            route.setText(getString(verified ? R.string.local_verified : R.string.local_usb,
                    selectedInput.getProductName(), selectedInput.getId()));
        } else {
            route.setText(verified ? R.string.local_system_verified : R.string.local_system);
        }
        chooseInput.setVisibility(usb == null ? View.GONE : View.VISIBLE);
        chooseInput.setEnabled(!busy() && !check.running());
    }

    private void chooseInput() {
        if (busy() || check.running()) return;
        updateInput();
        AudioDeviceInfo system = InputProbe.firstSystem(audio);
        java.util.ArrayList<AudioDeviceInfo> options = new java.util.ArrayList<>();
        options.add(system);
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (InputProbe.isUsb(device)) options.add(device);
        }
        String[] labels = new String[options.size()];
        int checked = 0;
        for (int i = 0; i < options.size(); i++) {
            AudioDeviceInfo device = options.get(i);
            if (device == null) labels[i] = getString(R.string.local_system);
            else labels[i] = getString(R.string.local_usb_choice,
                    device.getProductName() == null ? getString(R.string.local_usb_default_name)
                            : device.getProductName(), device.getId());
            if ((selectedInput == null && device == null)
                    || (selectedInput != null && device != null && selectedInput.getId() == device.getId())) checked = i;
        }
        new AlertDialog.Builder(this).setTitle(R.string.local_choose_input)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    selectedInput = options.get(which);
                    verified = false;
                    samplePlayed = false;
                    dialog.dismiss();
                    renderRoute();
                    renderCheck();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private boolean busy() { return journal.busy() || turns != null; }

    private boolean paused() { return ListeningState.paused(this); }

    private boolean usingVoice() {
        return busy() || turns != null || clip != null || check.running() || speaker.speaking();
    }

    private void togglePause() {
        if (!hasWindowFocus() || isFinishing()) return;
        if (!paused()) {
            ListeningState.pause(this);
            return;
        }
        int problem = ListeningState.resumeFromTap(this);
        if (problem != 0) {
            status.setText(problem);
            if (problem == R.string.local_mic_denied) microphone.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    private void pauseChanged(boolean paused) {
        if (paused) {
            samplePlayed = verified = false;
            renderRoute();
            if (usingVoice()) {
                stop(R.string.voice_paused);
                return;
            }
            speaker.stop();
        }
        // The pause applies to speech. A manually opened phone action keeps its own confirmation.
        if (!busy()) status.setText(paused ? R.string.voice_paused : R.string.voice_resumed);
        controls();
    }

    private void controls() {
        boolean idle = !busy();
        boolean paused = paused();
        dragon.mode(paused ? AvatarState.Mode.PAUSED
                : journal.needsConfirmation() ? AvatarState.Mode.CONFIRM
                : journal.busy() ? AvatarState.Mode.THINKING : AvatarState.Mode.IDLE);
        ((TextView) findViewById(R.id.voice_pause)).setText(paused ? R.string.voice_resume : R.string.voice_pause);
        read.setEnabled(!paused && turns == null);
        speechState.setVisibility(!paused && read.isChecked() ? View.VISIBLE : View.GONE);
        for (View view : actions) {
            int id = view.getId();
            boolean audio = id == R.id.local_speak || id == R.id.local_record || id == R.id.voice_start
                    || id == R.id.check_open;
            view.setEnabled(idle && (!audio || !paused));
            view.setAlpha(view.isEnabled() ? 1f : 0.55f);
        }
        for (int id : new int[]{R.id.local_play, R.id.local_erase}) {
            View button = findViewById(id);
            button.setEnabled(!paused && idle && clip != null);
            button.setAlpha(button.isEnabled() ? 1f : 0.5f);
        }
        findViewById(R.id.local_confirm).setVisibility(journal.needsConfirmation() ? View.VISIBLE : View.GONE);
        renderCheck();
    }

    private void clearTranscript() {
        transcript.setText("");
        transcript.setVisibility(View.GONE);
    }

    private void erase() {
        if (clip != null) clip.close();
        clip = null;
    }

    private void stop(int message) { stop(message, VoiceCheck.Result.STOPPED); }

    private void stop(int message, VoiceCheck.Result reason) {
        if (localAi != null) localAi.engine().cancel();
        clearSettingReadback();
        endConversation();
        voice.cancel();
        speaker.stop();
        dragon.cancel();
        check.interrupt(reason);
        clearApproval();
        boolean sent = torch.waiting();
        torch.close();
        if (journal.inPlan()) {
            if (sent) queue.finish(journal.current(), Outcome.REQUESTED);
            else queue.stop(journal.current());
            loadPlanStatus();
        }
        if (journal.finish(journal.current(), sent ? Outcome.REQUESTED : Outcome.CANCELLED)) {
            picker.dismiss();
            renderEvents();
        }
        findViewById(R.id.local_latency).setVisibility(View.GONE);
        erase();
        clearTranscript();
        usesUsb = fromVoice = false;
        meter.setProgress(0);
        status.setText(sent ? R.string.local_sent_before_stop : message);
        controls();
        scroll.scrollTo(0, 0);
    }

    private UUID begin(Action action) {
        clearSettingReadback();
        speaker.stop();
        clearTranscript();
        findViewById(R.id.local_latency).setVisibility(View.GONE);
        if (action != Action.PLAY) erase();
        findViewById(R.id.local_permissions).setVisibility(View.GONE);
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        input.clearFocus();
        scroll.scrollTo(0, 0);
        UUID id = journal.start(action);
        if (action == Action.VOICE && check.running() && !check.begin(id)) {
            throw new IllegalStateException("Overlapping voice checks");
        }
        fromVoice = action == Action.VOICE;
        usesUsb = fromVoice || action == Action.TEST || action == Action.PLAY;
        controls();
        return id;
    }

    private void complete(UUID id, Outcome outcome, int message) {
        complete(id, outcome, getString(message));
    }

    private void complete(UUID id, Outcome outcome, String message) {
        boolean plan = journal.inPlan();
        if (!journal.finish(id, outcome)) return;
        if (plan) {
            queue.finish(id, outcome);
            loadPlanStatus();
        }
        meter.setProgress(0);
        status.setText(message);
        clearApproval();
        if (check.owns(id)) {
            if (check.executed(id, outcome)) {
                speaker.say(message, ok -> {
                    if (!check.owns(id)) return;
                    check.spoken(id, ok);
                    if (!ok) status.setText(R.string.check_no_speech);
                    renderCheck();
                });
            }
        } else if (turns != null) {
            reply(outcome, message);
        } else if (!check.open() && fromVoice && read.isChecked() && outcome != Outcome.DENIED
                && (hasWindowFocus() || picker.showing())) {
            speaker.say(message, ok -> {});
        }
        usesUsb = fromVoice = false;
        controls();
        if (outcome == Outcome.DONE) dragon.gesture(AvatarState.Gesture.NOD);
        renderEvents();
    }

    private void permissionResult(boolean granted, int denied) {
        status.setText(granted ? R.string.local_granted : denied);
        findViewById(R.id.local_permissions).setVisibility(granted ? View.GONE : View.VISIBLE);
        renderCheck();
    }

    private void openPermissions() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            status.setText(R.string.home_unavailable);
        }
    }

    private boolean localAiReady() {
        if (localAi == null || !localAi.engine().nativeAvailable()) return false;
        LocalModelSpec spec = LocalModelPreferences.selected(this);
        return localAi.store().isInstalled(spec);
    }

    private void runLocalVoice(UUID id, String phrase) {
        var trace = toolSession;
        status.setText(R.string.talk_local_processing);
        controls();
        var schedule = LocalSchedule.parse(phrase);
        if (schedule != null && journal.active(id) && hasWindowFocus() && !journal.expired(id)) {
            complete(id, Outcome.DONE, schedule.execute(this));
            return;
        }
        localAiWorker.execute(() -> {
            try {
                LocalModelSpec spec = LocalModelPreferences.selected(this);
                if (!localAiReady()) throw new IOException("no local model");
                if (!spec.equals(localAi.engine().loadedModel())) {
                    localAi.engine().unload();
                    localAi.load(spec);
                }
                localAi.engine().setSystemPrompt(LocalVpn.instructions(phrase, LocalAgent.SYSTEM_PROMPT));
                String raw = localAi.engine().generateBlocking(localFacts.augment(phrase) + spec.promptSuffix(), 256);
                String vpn = LocalVpn.proposal(phrase, AgentChat.visibleReply(raw));
                if (vpn != null && !vpn.equals("PROBE")) {
                    runOnUiThread(() -> {
                        if (!journal.active(id)) return;
                        if (!hasWindowFocus() || journal.expired(id)) {
                            complete(id, Outcome.EXPIRED, R.string.local_expired);
                            return;
                        }
                        localAiWorker.execute(() -> {
                            if (!journal.active(id)) return;
                            String report = LocalVpn.execute(this, vpn, phrase, McpJournal.Source.LOCAL_VOICE, trace);
                            runOnUiThread(() -> { if (journal.active(id)) complete(id, Outcome.DONE, report); });
                        });
                    });
                    return;
                }
                LocalToolCallParser.Parsed parsed = LocalToolCallParser.parse(raw);
                if (parsed.kind() == LocalToolCallParser.Kind.TOOL) {
                    runOnUiThread(() -> {
                        if (!journal.active(id)) return;
                        if (!hasWindowFocus() || journal.expired(id)) {
                            complete(id, Outcome.EXPIRED, R.string.local_expired);
                            return;
                        }
                        localAiWorker.execute(() -> {
                            if (!journal.active(id)) return;
                            var approval = new java.util.concurrent.atomic.AtomicReference<android.app.PendingIntent>();
                            var result = PhoneRuntime.run(this, parsed, approval::set, trace);
                            runOnUiThread(() -> {
                                if (!journal.active(id)) return;
                                boolean success = result.has("data");
                                if (approval.get() != null) {
                                    if (!hasWindowFocus() || journal.expired(id)) {
                                        complete(id, Outcome.EXPIRED, R.string.local_expired);
                                        return;
                                    }
                                    try { approval.get().send(); }
                                    catch (android.app.PendingIntent.CanceledException expired) {
                                        complete(id, Outcome.EXPIRED, R.string.local_expired);
                                        return;
                                    }
                                }
                                Outcome outcome = approval.get() != null ? Outcome.REQUESTED : success ? Outcome.DONE : Outcome.REJECTED;
                                if (parsed.text().equals("nos_store_app_install") || parsed.text().equals("nos_store_status")
                                        || parsed.text().equals("nos_store_install") || parsed.text().equals("nos_sotre_install")) {
                                    outcome = switch (result.get("status").getAsString()) {
                                        case "done", "already_installed" -> Outcome.DONE;
                                        case "submitted", "pending_confirmation", "waiting_store", "waiting_appgallery", "external_search" -> Outcome.REQUESTED;
                                        default -> Outcome.REJECTED;
                                    };
                                }
                                complete(id, outcome, result.toString());
                            });
                        });
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (!journal.active(id)) return;
                    if (parsed.kind() == LocalToolCallParser.Kind.COMMAND
                            || parsed.kind() == LocalToolCallParser.Kind.PROPOSAL) {
                        if (showText.isChecked()) {
                            transcript.setText(phrase);
                            transcript.setVisibility(View.VISIBLE);
                        }
                        if (parsed.kind() == LocalToolCallParser.Kind.PROPOSAL) {
                            dispatchProposal(id, parsed.command());
                        } else {
                            dispatch(id, LocalRequest.plain(parsed.command()), false, true);
                        }
                    } else if (parsed.kind() == LocalToolCallParser.Kind.ANSWER) {
                        complete(id, Outcome.DONE, parsed.text());
                    } else {
                        complete(id, Outcome.REJECTED, R.string.voice_clarify);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (journal.active(id)) complete(id, Outcome.REJECTED, R.string.voice_clarify);
                });
            }
        });
    }

    private void startConversation() {
        if (paused() || busy() || check.open() || !hasWindowFocus() || isFinishing()) return;
        updateInput();
        turns = new VoiceTurns();
        toolSession = new McpJournal.Session();
        voiceState.setVisibility(View.VISIBLE);
        status.setText(R.string.voice_next);
        status.postDelayed(sessionTimeout, VoiceTurns.TIMEOUT_MS);
        listen(begin(Action.VOICE));
    }

    private void endConversation() {
        if (turns == null) return;
        turns.stop();
        turns = null;
        status.removeCallbacks(sessionTimeout);
        status.removeCallbacks(nextQuestion);
        voiceState.setVisibility(View.GONE);
    }

    private boolean canListen() {
        updateInput();
        if (turns == null) return false;
        if (paused()) stop(R.string.voice_paused);
        else if (!hasWindowFocus() || isFinishing()) stop(R.string.local_stopped);
        else if (audio.getMode() != AudioManager.MODE_NORMAL) stop(R.string.voice_call);
        else if (!InputProbe.present(audio, selectedInput)) stop(R.string.local_input_changed);
        else if (audio.isMicrophoneMute()) stop(R.string.voice_muted);
        return turns != null;
    }

    private void listen(UUID id) {
        if (!canListen()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            complete(id, Outcome.DENIED, R.string.local_mic_denied);
            microphone.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        verified = false;
        renderRoute();
        voiceState.setText(R.string.local_preparing);
        VoiceWorker.Mode capture = turns.armed() ? VoiceWorker.Mode.ADDRESS : VoiceWorker.Mode.FOLLOW_UP;
        voice.utterance(getApplicationContext(), selectedInput, capture, () -> journal.active(id), new DialogVoice.Listener() {
            @Override public void status(int message) {
                if (!journal.active(id)) return;
                meter.setProgress(0);
                dragon.mode(message == R.string.voice_wait || message == R.string.voice_hearing
                        ? AvatarState.Mode.LISTENING : AvatarState.Mode.THINKING);
                if (message != R.string.voice_wait) {
                    voiceState.setText(message);
                    return;
                }
                verified = true;
                renderRoute();
                voiceState.setText(turns.armed() ? getString(R.string.voice_wake)
                        : getString(R.string.voice_question, turns.answers() + 1, VoiceTurns.LIMIT));
            }

            @Override public void level(int level) { meter.setProgress(level); }

            @Override public void recognized(String text) {
                if (!journal.active(id) || !canListen()) return;
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    stop(R.string.local_mic_denied);
                    return;
                }
                switch (turns.accept(text)) {
                    case PAUSE -> ListeningState.pause(LocalActivity.this);
                    case ASK -> {
                        status.setText(R.string.voice_ask);
                        listen(id);
                    }
                    case ANSWER -> {
                        if (showText.isChecked()) {
                            transcript.setText(text);
                            transcript.setVisibility(View.VISIBLE);
                        }
                        dispatch(id, turns.command(), false);
                    }
                    case CLARIFY -> {
                        String phrase = turns.lastText();
                        var install = ApkRequest.parse(phrase);
                        if ((install != null && install.expected() != null || AppSearch.Query.parse(phrase) != null)
                                && hasWindowFocus() && !journal.expired(id)) {
                            complete(id, Outcome.REQUESTED, R.string.store_searching);
                            StoreActivity.open(LocalActivity.this, phrase);
                        } else if (localAiReady() && !phrase.isBlank()) runLocalVoice(id, phrase);
                        else complete(id, Outcome.REJECTED, R.string.voice_clarify);
                    }
                    case REJECT -> complete(id, Outcome.REJECTED, R.string.voice_clarify);
                    case STOP, IGNORE -> stop(R.string.local_stopped);
                    case NO_WAKE -> complete(id, Outcome.REJECTED, R.string.voice_no_wake);
                }
            }

            @Override public void failed(int message) {
                if (message == R.string.local_wrong_input || message == R.string.local_record_error) {
                    verified = false;
                    renderRoute();
                }
                complete(id, Outcome.ERROR, message);
            }
        });
    }

    private void reply(Outcome outcome, String message) {
        VoiceTurns session = turns;
        boolean clarification = outcome == Outcome.REJECTED && session.command() == LocalCommand.UNKNOWN;
        if (!session.replying() || (outcome != Outcome.DONE && !clarification)) {
            endConversation();
            return;
        }
        voiceState.setText(R.string.voice_reply);
        Consumer<Boolean> finished = ok -> {
            if (session != turns) return;
            if (!ok) {
                stop(R.string.local_no_voice);
                return;
            }
            if (session.afterReply()) {
                // Leave a short gap after the audio output drains before reopening the microphone.
                status.postDelayed(nextQuestion, 500);
            } else {
                endConversation();
                controls();
            }
        };
        if (read.isChecked() && speaker.ready()) speaker.say(message, finished);
        else finished.accept(true);
    }

    private void capture(boolean diagnostic) {
        if (paused() || busy() || !hasWindowFocus() || isFinishing()) return;
        updateInput();
        if (audio.getMode() != AudioManager.MODE_NORMAL || audio.isMicrophoneMute()) {
            stop(audio.getMode() != AudioManager.MODE_NORMAL ? R.string.voice_call : R.string.voice_muted);
            return;
        }
        if (check.open() && (diagnostic ? check.phase() != Phase.SETUP : check.phase() != Phase.READY)) return;
        if (check.running() && !checkConditions()) return;
        if (diagnostic) samplePlayed = false;
        toolSession = new McpJournal.Session();
        UUID id = begin(diagnostic ? Action.TEST : Action.VOICE);
        verified = false;
        renderRoute();
        if (!InputProbe.present(audio, selectedInput)) {
            complete(id, Outcome.ERROR, R.string.local_input_changed);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            complete(id, Outcome.DENIED, R.string.local_mic_denied);
            microphone.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        status.setText(diagnostic ? R.string.local_connecting : R.string.local_preparing);
        voice.capture(getApplicationContext(), selectedInput, diagnostic, () -> journal.active(id), new VoiceWorker.Listener() {
            @Override public void status(int message) {
                meter.setProgress(0);
                status.setText(message);
                dragon.mode(AvatarState.Mode.THINKING);
            }

            @Override public void frame(int tenths, int level) {
                if (tenths == 1) {
                    dragon.mode(AvatarState.Mode.LISTENING);
                    verified = true;
                    renderRoute();
                }
                if (tenths == 1 || tenths % 10 == 0) {
                    status.setText(getString(diagnostic ? R.string.local_test_progress : R.string.local_speech_progress,
                            tenths / 10, diagnostic ? CaptureMeter.TEST_SECONDS : CaptureMeter.COMMAND_SECONDS));
                }
                meter.setProgress(level);
            }

            @Override public void recorded(InputProbe.Clip test) {
                if (!journal.active(id) || paused()) {
                    test.close();
                    return;
                }
                clip = test;
                if (test.hasSignal()) complete(id, Outcome.DONE, R.string.local_recorded);
                else complete(id, Outcome.ERROR, R.string.local_silent);
            }

            @Override public void recognized(LocalCommand.Speech speech, long decodingMs) {
                updateInput();
                if (!journal.active(id)) return;
                int problem = ListeningState.inputProblem(LocalActivity.this);
                if (problem != 0) {
                    stop(problem);
                    return;
                }
                String text = speech.text();
                if ("ru".equals(VoiceLanguages.selected(LocalActivity.this)) && VoiceTurns.requestsPause(text)) {
                    ListeningState.pause(LocalActivity.this);
                    return;
                }
                TextView latency = findViewById(R.id.local_latency);
                latency.setText(getString(R.string.local_latency, decodingMs));
                latency.setVisibility(View.VISIBLE);
                if (showText.isChecked() && !text.isBlank()) {
                    transcript.setText(text);
                    transcript.setVisibility(View.VISIBLE);
                }
                // The guided check only accepts the original exact steps, never a parameterized launch.
                LocalRequest request = check.open() ? speech.guidedRequest() : speech.request();
                if (check.open()) {
                    if (!checkConditions()) return;
                    if (!check.recognize(id, request.command(), decodingMs)) {
                        complete(id, Outcome.REJECTED, R.string.check_mismatch);
                        return;
                    }
                }
                dispatch(id, request, false);
            }

            @Override public void failed(int message) {
                if (message == R.string.local_wrong_input || message == R.string.local_record_error) {
                    verified = false;
                    renderRoute();
                }
                complete(id, Outcome.ERROR, message);
            }
        });
    }

    private void play() {
        if (paused() || clip == null || busy() || !hasWindowFocus()) return;
        if (audio.getMode() != AudioManager.MODE_NORMAL) {
            stop(R.string.voice_call);
            return;
        }
        UUID id = begin(Action.PLAY);
        status.setText(R.string.local_playing);
        voice.play(clip, () -> journal.active(id),
                () -> {
                    samplePlayed = clip != null && clip.hasSignal();
                    complete(id, Outcome.DONE, samplePlayed ? R.string.local_played : R.string.local_silent);
                },
                () -> complete(id, Outcome.ERROR, R.string.local_play_error));
    }

    private void submit() {
        LocalRequest request = CommandPhrases.parse(VoiceLanguages.selected(this), input.getText().toString());
        input.setText("");
        if (!check.open() && !busy() && hasWindowFocus()) {
            dispatch(begin(Action.TEXT), request, false);
        }
    }

    private void manual(LocalCommand command) {
        if (!check.open() && !busy() && hasWindowFocus()) {
            dispatch(begin(Action.MANUAL), command, false);
        }
    }

    private void loadPlanStatus() {
        queue.latest(snapshot -> {
            if (isDestroyed() || journal.inPlan()) return;
            TextView previous = findViewById(R.id.plan_previous);
            if (snapshot == null) {
                previous.setVisibility(View.GONE);
                return;
            }
            int message = switch (snapshot.state()) {
                case RESTART -> R.string.plan_restart;
                case UNKNOWN -> R.string.plan_unknown;
                case EXPIRED -> R.string.local_expired;
                case CANCELLED -> R.string.local_stopped;
                case ERROR -> R.string.local_failure;
                case REQUESTED -> R.string.local_on_requested;
                case DONE -> R.string.plan_done;
            };
            previous.setText(getString(R.string.plan_previous, getString(message)));
            previous.setVisibility(View.VISIBLE);
        });
    }

    private void startPlan() {
        if (check.open() || busy() || !hasWindowFocus()) return;
        UUID id = begin(Action.BATTERY_TORCH);
        Step step = journal.turn().torch(2, journal.call(), true);
        status.setText(R.string.plan_reading);
        queue.start(id, UUID.randomUUID(), step.call(), reply -> {
            if (!journal.active(id)) return;
            if (reply.outcome() != Outcome.DONE) {
                complete(id, reply.outcome(), reply.text());
                return;
            }
            if (!hasWindowFocus() || isFinishing()) {
                stop(R.string.local_stopped);
                return;
            }
            status.setText(getString(R.string.plan_proposal, reply.text()));
            long shown = journal.proposeTorch(step);
            armApproval(id, LocalCommand.LIGHT_ON, choice -> {
                if (choice == LocalCommand.LIGHT_ON) confirmPlan(step, shown);
            });
            controls();
        });
    }

    private void confirmPlan(Step step, long shown) {
        UUID id = step.task();
        if (!journal.active(id) || !hasWindowFocus() || isFinishing()) return;
        clearApproval();
        findViewById(R.id.local_confirm).setVisibility(View.GONE);
        status.setText(R.string.plan_checking);
        queue.claim(id, step.call(), shown, () -> journal.consumeTorch(step), claimed -> {
            if (!journal.active(id) || torch.waiting()) return;
            if (!claimed) {
                if (SystemClock.elapsedRealtime() - shown >= TaskJournal.APPROVAL_MS) {
                    complete(id, Outcome.EXPIRED, R.string.local_expired);
                } else complete(id, Outcome.ERROR, R.string.local_failure);
                return;
            }
            if (!hasWindowFocus() || isFinishing()) stop(R.string.local_stopped);
            else setTorch(id, LocalCommand.LIGHT_ON);
        });
    }

    private void armApproval(UUID id, LocalCommand command) {
        armApproval(id, command, choice -> dispatch(id, choice, true));
    }

    private void armApproval(UUID id, LocalCommand command, Consumer<LocalCommand> choose) {
        boolean light = command == LocalCommand.LIGHT_ON || command == LocalCommand.LIGHT_OFF
                || command == LocalCommand.LIGHT_CHOICE;
        findViewById(R.id.local_yes_on).setVisibility(light && command != LocalCommand.LIGHT_OFF ? View.VISIBLE : View.GONE);
        findViewById(R.id.local_yes_off).setVisibility(light && command != LocalCommand.LIGHT_ON ? View.VISIBLE : View.GONE);
        findViewById(R.id.action_confirm).setVisibility(light ? View.GONE : View.VISIBLE);
        findViewById(R.id.action_confirm).setOnClickListener(v -> choose.accept(command));
        findViewById(R.id.local_yes_on).setOnClickListener(v -> choose.accept(LocalCommand.LIGHT_ON));
        findViewById(R.id.local_yes_off).setOnClickListener(v -> choose.accept(LocalCommand.LIGHT_OFF));
        approvalTimeout = () -> {
            if (journal.expired(id)) complete(id, Outcome.EXPIRED, R.string.local_expired);
        };
        status.postDelayed(approvalTimeout, TaskJournal.APPROVAL_MS);
    }

    private void clearApproval() {
        if (approvalTimeout == null) return;
        status.removeCallbacks(approvalTimeout);
        approvalTimeout = null;
        findViewById(R.id.local_yes_on).setOnClickListener(null);
        findViewById(R.id.local_yes_off).setOnClickListener(null);
        findViewById(R.id.action_confirm).setOnClickListener(null);
    }

    private void dispatch(UUID id, LocalCommand command, boolean confirmed) {
        dispatch(id, LocalRequest.plain(command), confirmed);
    }


    private void dispatchProposal(UUID id, LocalCommand command) {
        try (var log = new McpJournal(this, McpJournal.Source.LOCAL_VOICE, PhoneToolRegistry.name(command), null, toolSession)) {
            if (!journal.selectProposal(id, command)) {
                log.status("blocked");
                complete(id, Outcome.REJECTED, R.string.local_rejected);
                return;
            }
            armApproval(id, command);
            log.status("pending_confirmation");
        }
        String label = getString(TaskLabels.action(Action.valueOf(command.name())));
        status.setText(getString(R.string.local_action_confirm, label));
        controls();
    }
    private void dispatch(UUID id, LocalRequest request, boolean confirmed) {
        dispatch(id, request, confirmed, false);
    }

    private void dispatch(UUID id, LocalRequest request, boolean confirmed, boolean voiceTool) {
        LocalCommand command = request.command();
        if (journal.expired(id)) {
            complete(id, Outcome.EXPIRED, R.string.local_expired);
            return;
        }
        if (check.running() && !checkConditions()) return;
        if (confirmed) {
            if (!journal.confirm(id, command)) return;
            clearApproval();
            controls();
        } else if (!journal.select(id, command)) {
            complete(id, Outcome.REJECTED, R.string.local_rejected);
            return;
        }
        if (!hasWindowFocus() || isFinishing()) {
            stop(R.string.local_stopped);
            return;
        }
        switch (command) {
            case UNKNOWN -> {
                switch (request.issue()) {
                    case NONE -> complete(id, Outcome.REJECTED, R.string.local_unknown);
                    case ALARM_TIME -> complete(id, Outcome.REJECTED, R.string.alarm_clarify);
                    case MISMATCH -> complete(id, Outcome.REJECTED, R.string.local_repeat);
                    case CANCELLED -> complete(id, Outcome.CANCELLED, R.string.local_stopped);
                    case UNSUPPORTED_SYSTEM_CONTROL ->
                            complete(id, Outcome.REJECTED, R.string.local_unsupported_system_control);
                }
            }
            case APPS -> {
                status.setText(R.string.local_opening);
                picker.open(journal.turn(), request.query(), shown -> complete(id, shown ? Outcome.CHOOSER : Outcome.ERROR,
                        shown ? R.string.local_choose_app : request.query() == null
                                ? R.string.home_unavailable : R.string.action_no_app));
            }
            case LIGHT_ON, LIGHT_OFF, LIGHT_CHOICE -> {
                if (journal.needsConfirmation()) {
                    armApproval(id, command);
                    status.setText(journal.turn().source() == Source.TRUSTED_WEB ? R.string.web_torch_proposal
                            : command == LocalCommand.LIGHT_CHOICE ? R.string.local_choose_light
                            : command == LocalCommand.LIGHT_ON ? R.string.local_confirm_on : R.string.local_confirm_off);
                    controls();
                } else setTorch(id, command);
            }
            case ALARM -> {
                startActivity(AlarmActivity.draft(this, request.alarm(), journal.turn()));
                complete(id, Outcome.CHOOSER, R.string.alarm_draft);
            }
            case MOVIE -> {
                movies = MediaActions.movieChooser(this, journal.turn(), request.query());
                complete(id, Outcome.CHOOSER, R.string.media_choose);
            }
            case PLAY_MUSIC, PAUSE_MUSIC, PREVIOUS_TRACK, NEXT_TRACK, JAZZ, RADIO -> {
                boolean external = command == LocalCommand.JAZZ || command == LocalCommand.RADIO;
                if (journal.needsConfirmation()) {
                    armApproval(id, command);
                    String name = getString(TaskLabels.action(Action.valueOf(command.name())));
                    status.setText(getString(external ? R.string.media_web_confirm : R.string.media_key_confirm, name));
                    controls();
                    return;
                }
                boolean sent = external ? MediaActions.open(this, MediaActions.destination(command))
                        : MediaActions.send(this, command);
                complete(id, sent ? Outcome.REQUESTED : Outcome.ERROR,
                        !sent ? R.string.home_unavailable : external ? R.string.media_opened : R.string.media_sent);
            }
            case WIFI_ON, WIFI_OFF, BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF,
                    POWER_SAVE_ON, POWER_SAVE_OFF,
                    BRIGHTNESS_UP, BRIGHTNESS_DOWN, ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT -> {
                status.setText(R.string.local_opening);
                SettingsOperations.open(this, command, () -> journal.active(id), result -> {
                    if (result.outcome() == Outcome.CHOOSER) watchSetting(id, command, result.expectedValue());
                    complete(id, result.outcome(), result.message());
                });
            }
            case VOLUME_UP, VOLUME_DOWN -> {
                if (journal.needsConfirmation()) {
                    armApproval(id, command);
                    status.setText(command == LocalCommand.VOLUME_UP
                            ? R.string.control_confirm_louder : R.string.control_confirm_quieter);
                    controls();
                    return;
                }
                LocalTools.Reply result = SettingsOperations.volume(this, command == LocalCommand.VOLUME_UP);
                complete(id, result.outcome(), result.text());
            }
            case BATTERY, TIME, DATE, STORAGE -> execute(id, command, voiceTool);
        }
    }

    private void clearSettingReadback() {
        if (settingReadback != null) status.removeCallbacks(settingReadback);
        settingReadback = null;
    }

    private void watchSetting(UUID id, LocalCommand command, Integer expectedValue) {
        settingReadback = new Runnable() {
            private int remaining = 10;
            @Override public void run() {
                if (this != settingReadback || isFinishing() || isDestroyed() || busy()) return;
                SettingsOperations.Result result = SettingsOperations.observe(
                        LocalActivity.this, command, expectedValue);
                if (result != null && result.outcome() == Outcome.DONE) {
                    if (journal.observed(id, command)) {
                        status.setText(result.message());
                        renderEvents();
                    }
                } else if (--remaining > 0) {
                    status.setText(R.string.control_verifying);
                    status.postDelayed(this, 400);
                    return;
                } else {
                    status.setText(result == null ? R.string.control_unconfirmed : result.message());
                }
                clearSettingReadback();
            }
        };
    }

    private void setTorch(UUID id, LocalCommand command) {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            complete(id, Outcome.DENIED, R.string.local_camera_denied);
            camera.launch(Manifest.permission.CAMERA);
        } else execute(id, command, false);
    }

    private void execute(UUID id, LocalCommand command, boolean voiceTool) {
        // Serialize the final permission check, dispatch and Stop on the main thread.
        if (!journal.active(id)) return;
        LocalTools.Reply result = voiceTool ? LocalTools.executeTool(this, journal.call(), command, McpJournal.Source.LOCAL_VOICE, toolSession)
                : LocalTools.execute(this, journal.call(), command);
        if (result.torchCamera() == null) {
            complete(id, result.outcome(), result.text());
            return;
        }
        boolean on = command == LocalCommand.LIGHT_ON;
        status.setText(R.string.local_verifying);
        torch.observe(result.torchCamera(), on, confirmed -> {
            if (confirmed) complete(id, Outcome.DONE, on ? R.string.local_light_on : R.string.local_light_off);
            else complete(id, result.outcome(), result.text());
        });
    }

    private VoiceCheck.Conditions conditions() {
        return new VoiceCheck.Conditions(InputProbe.present(audio, selectedInput), samplePlayed, network.offline(),
                checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
                speaker != null && speaker.ready());
    }

    private void renderCheck() {
        panel.render(conditions(), busy(), clip != null);
        if (paused()) {
            meter.setVisibility(View.GONE);
            for (int id : new int[]{R.id.check_record, R.id.check_play, R.id.check_start}) {
                findViewById(id).setEnabled(false);
            }
        }
    }

    private void networkChanged() {
        if (check.running() && !network.offline()) {
            stop(R.string.check_network_changed, VoiceCheck.Result.NETWORK_CHANGED);
        } else {
            renderCheck();
        }
    }

    private boolean checkConditions() {
        if (!network.offline()) {
            stop(R.string.check_network_changed, VoiceCheck.Result.NETWORK_CHANGED);
            return false;
        }
        if (!InputProbe.present(audio, selectedInput)) {
            stop(R.string.local_input_changed, VoiceCheck.Result.USB_CHANGED);
            return false;
        }
        return true;
    }

    private void openCheck() {
        if (paused() || busy() || check.open()) return;
        speaker.stop();
        clearTranscript();
        input.setText("");
        input.clearFocus();
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        findViewById(R.id.local_latency).setVisibility(View.GONE);
        findViewById(R.id.local_permissions).setVisibility(View.GONE);
        check.setup();
        network.listen();
        status.setText(R.string.check_intro);
        updateInput();
        scroll.scrollTo(0, 0);
    }

    private void startCheck() {
        if (paused() || busy() || !hasWindowFocus()) return;
        updateInput();
        if (!check.start(conditions())) return;
        erase();
        status.setText(R.string.check_ready);
        controls();
        scroll.scrollTo(0, 0);
    }

    private void rate(boolean ok) {
        if (check.phase() != Phase.REVIEW || !hasWindowFocus() || !checkConditions()) return;
        check.rate(ok);
        clearTranscript();
        findViewById(R.id.local_latency).setVisibility(View.GONE);
        status.setText(check.running() ? (ok ? R.string.check_confirmed : R.string.check_unconfirmed)
                : R.string.check_finished);
        renderCheck();
        scroll.scrollTo(0, 0);
    }

    private void back() {
        if (!check.open()) {
            finish();
        } else if (check.running() || busy()) {
            stop(R.string.local_stopped);
        } else {
            check.close();
            network.close();
            stop(R.string.local_ready);
        }
    }

    private void renderEvents() {
        DateFormat clock = DateFormat.getTimeInstance(DateFormat.MEDIUM);
        StringBuilder lines = new StringBuilder();
        for (TaskJournal.Event event : journal.recent()) {
            int action = TaskLabels.action(event.action());
            int outcome = TaskLabels.outcome(event.result());
            if (lines.length() > 0) lines.append('\n');
            lines.append(getString(R.string.local_event, clock.format(new Date(event.time())),
                    getString(action), getString(outcome)));
        }
        if (lines.length() == 0) events.setText(R.string.local_empty);
        else events.setText(lines);
    }
}
