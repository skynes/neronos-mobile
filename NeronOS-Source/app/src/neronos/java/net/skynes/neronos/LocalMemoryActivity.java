package net.skynes.neronos;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

import net.skynes.neronos.localai.LocalFactsMemory;

import java.util.List;

/** Explicit, phone-only management of facts included in local prompts. */
public final class LocalMemoryActivity extends AppCompatActivity {
    private LocalFactsMemory facts;
    private EditText input;
    private TextView list, status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_local_memory);
        findViewById(R.id.local_memory_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout()
                    | android.view.WindowInsets.Type.ime());
            view.setPadding(bars.left + 22, bars.top + 22, bars.right + 22, bars.bottom + 22);
            return insets;
        });
        facts = new LocalFactsMemory(this);
        input = findViewById(R.id.local_memory_input);
        list = findViewById(R.id.local_memory_list);
        status = findViewById(R.id.local_memory_status);
        findViewById(R.id.local_memory_back).setOnClickListener(v -> finish());
        findViewById(R.id.local_memory_add).setOnClickListener(v -> add());
        findViewById(R.id.local_memory_clear).setOnClickListener(v -> {
            facts.clear();
            status.setText(R.string.local_memory_cleared);
            render();
        });
        render();
    }

    private void add() {
        if (facts.add(input.getText().toString())) {
            input.setText("");
            status.setText(R.string.local_memory_added);
            render();
        } else {
            status.setText(R.string.local_memory_invalid);
        }
    }

    private void render() {
        List<String> values = facts.facts();
        if (values.isEmpty()) {
            list.setText(R.string.local_memory_empty);
            return;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) text.append('\n');
            text.append('•').append(' ').append(values.get(i));
        }
        list.setText(text);
    }
}
