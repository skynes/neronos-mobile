package net.skynes.neronos;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;
import com.f2p.neron.classes.capabilities.ApprovalStore;
import com.f2p.neron.classes.capabilities.PolicyEngine.Operation;
import com.f2p.neron.classes.capabilities.PolicyEngine.Step;

import java.util.List;
import java.util.UUID;

/** No playback or login claim: Android decides which existing media session receives a key. */
final class MediaActions {
    private MediaActions() {}

    static int key(LocalCommand command) {
        return switch (command) {
            case PLAY_MUSIC -> KeyEvent.KEYCODE_MEDIA_PLAY;
            case PAUSE_MUSIC -> KeyEvent.KEYCODE_MEDIA_PAUSE;
            case NEXT_TRACK -> KeyEvent.KEYCODE_MEDIA_NEXT;
            case PREVIOUS_TRACK -> KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            default -> throw new IllegalArgumentException("Not a transport command");
        };
    }

    static boolean send(Context context, LocalCommand command) {
        int code = key(command);
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return false;
        long now = SystemClock.uptimeMillis();
        try {
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    static String link(LocalCommand command) {
        return switch (command) {
            case JAZZ -> "https://open.spotify.com/search/jazz";
            case RADIO -> "https://www.bbc.co.uk/sounds/play/live/bbc_radio_one";
            default -> throw new IllegalArgumentException("Not a player link");
        };
    }

    static Uri destination(LocalCommand command) { return Uri.parse(link(command)); }

    static Uri movieSearch(boolean youtube, String title) {
        String base = youtube ? "https://www.youtube.com/results" : "https://www.kinopoisk.ru/index.php";
        return Uri.parse(base).buildUpon().appendQueryParameter(youtube ? "search_query" : "kp_query", title).build();
    }

    static boolean open(Context context, Uri destination) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, destination).addCategory(Intent.CATEGORY_BROWSABLE));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    private static Step search(LocalTurn turn, UUID call, boolean youtube, String title) {
        Uri link = movieSearch(youtube, title);
        return turn.step(2, call, Operation.MOVIE_SEARCH, link.getHost(), link.toString());
    }

    static AlertDialog movieChooser(AppCompatActivity host, LocalTurn turn, String initial) {
        EditText title = new EditText(host);
        title.setHint(R.string.media_title_hint);
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        title.setSingleLine();
        title.setSaveEnabled(false);
        title.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        title.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ApprovalStore approval = new ApprovalStore(SystemClock::elapsedRealtime);
        UUID call = UUID.randomUUID();
        var chooser = new AlertDialog.Builder(host).setTitle(R.string.media_movie)
                .setMessage(R.string.media_privacy)
                .setView(title)
                .setPositiveButton(R.string.media_youtube, null)
                .setNeutralButton(R.string.media_kino, null)
                .setNegativeButton(android.R.string.cancel, null).show();
        title.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                String query = text.toString().trim();
                if (query.isEmpty()) approval.revoke();
                else approval.present(List.of(search(turn, call, true, query), search(turn, call, false, query)));
            }
        });
        if (initial != null) title.setText(initial);
        for (int button : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL}) {
            chooser.getButton(button).setOnClickListener(v -> {
                String query = title.getText().toString().trim();
                if (query.isEmpty()) {
                    title.setError(host.getString(R.string.media_title_hint));
                    return;
                }
                if (!chooser.isShowing() || host.isFinishing()) return;
                Step choice = search(turn, call, button == AlertDialog.BUTTON_POSITIVE, query);
                if (!approval.consume(choice)) {
                    Toast.makeText(host, R.string.local_expired, Toast.LENGTH_SHORT).show();
                    chooser.dismiss();
                    return;
                }
                boolean sent = open(host, Uri.parse(choice.arguments()));
                Toast.makeText(host, sent ? R.string.media_opened : R.string.home_unavailable,
                        Toast.LENGTH_SHORT).show();
                chooser.dismiss();
            });
        }
        chooser.setOnDismissListener(d -> title.setText(""));
        return chooser;
    }
}
