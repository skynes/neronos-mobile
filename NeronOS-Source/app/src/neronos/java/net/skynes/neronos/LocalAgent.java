package net.skynes.neronos;

import android.content.Context;

import java.util.UUID;

/** Executes read-only commands; mutating proposals are returned for UI confirmation only. */
final class LocalAgent {
    private static final String INSTRUCTIONS =
            "You are Neron running locally on the phone. Reply in the user's language. "
                    + "Return exactly one JSON object without markdown: "
                    + "{\"kind\":\"answer\",\"text\":\"short answer\"} "
                    + "or a listed tool call like {\"name\":\"nos_device_time\",\"arguments\":{}}. "
                    + "For enum lists choose one scalar value. Proposals require owner confirmation. "
                    + "Never claim a proposal or action happened before the phone confirms it. "
                    + "Do not claim internet or cloud access. Tools:";
    private static final boolean POWER_GESTURES = PowerGestureTools.available(com.f2p.neron.App.getApplication());
    static final String SYSTEM_PROMPT = INSTRUCTIONS + PhoneToolRegistry.prompt(true, POWER_GESTURES);
    static final String CHAT_PROMPT = INSTRUCTIONS + PhoneToolRegistry.prompt(false, POWER_GESTURES);

    record Reply(String text, boolean toolCall) {}

    private LocalAgent() {}

    static Reply resolve(Context context, String raw) {
        return resolve(context, raw, new McpJournal.Session());
    }

    static Reply resolve(Context context, String raw, McpJournal.Session trace) {
        LocalToolCallParser.Parsed parsed = LocalToolCallParser.parse(raw);
        if (parsed.kind() == LocalToolCallParser.Kind.TOOL) {
            return new Reply(PhoneRuntime.run(context, parsed, null, trace).toString(), true);
        }
        if (parsed.kind() == LocalToolCallParser.Kind.ANSWER) return new Reply(parsed.text(), false);
        if (parsed.kind() == LocalToolCallParser.Kind.PROPOSAL) {
            String text = parsed.text().isBlank() ? "Confirmation is required on this phone." : parsed.text();
            return new Reply(text, false);
        }
        if (parsed.kind() != LocalToolCallParser.Kind.COMMAND) return new Reply(raw.trim(), false);
        LocalTools.Reply result = LocalTools.executeTool(context, UUID.randomUUID(), parsed.command(), McpJournal.Source.LOCAL_CHAT, trace);
        return new Reply(result.text(), true);
    }
}

