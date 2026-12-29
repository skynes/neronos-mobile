package net.skynes.neronos;

public final class AssistantActivity extends DragonChatActivity {
    @Override boolean overlay() { return true; }
    @Override boolean assistantSession() { return !getIntent().hasExtra("dragonTicket"); }
}
