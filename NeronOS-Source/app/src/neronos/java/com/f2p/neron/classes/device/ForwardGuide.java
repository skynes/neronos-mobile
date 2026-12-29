package com.f2p.neron.classes.device;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;

final class ForwardGuide {
    record Target(Rect bounds, AccessibilityNodeInfo node) {}
    final String owner;
    final boolean automatic;
    private final byte[] salt = new byte[16];
    private final ForwardMatch match = new ForwardMatch();
    private ForwardMatch.Page last;
    private final boolean whatsapp;
    private static final String WA = "com.whatsapp:id/";
    private static final String CHAT_ROW = WA + "contact_row_container";
    private final ForwardChat chat = new ForwardChat();
    private int settingsWindow = -1;
    private String route;
    private long expires;

    ForwardGuide(String owner, boolean automatic) {
        this.owner = owner;
        this.automatic = automatic;
        whatsapp = automatic && owner.equals("com.whatsapp");
        new SecureRandom().nextBytes(salt);
    }

    private String token(CharSequence text) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            return Base64.getEncoder().encodeToString(digest.digest(text.toString().strip().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    boolean click(AccessibilityEvent event) {
        if (whatsapp) {
            if (event.getWindowId() == settingsWindow) route = null;
            var source = event.getSource();
            String title = source != null && CHAT_ROW.equals(source.getViewIdResourceName())
                    ? label(source, "conversations_row_contact_name") : null;
            chat.click(event.getWindowId(), title);
            return title != null;
        }
        match.reset();
        if (event.isPassword() || event.isAccessibilityDataSensitive()) return false;
        var node = event.getSource();
        var labels = new HashSet<String>();
        if (node == null) {
            for (var text : event.getText()) if (text != null) labels.add(token(text));
            if (event.getContentDescription() != null) labels.add(token(event.getContentDescription()));
        }
        return match.click(last, event.getWindowId(), node == null ? null : node.hashCode(), labels,
                SystemClock.elapsedRealtime());
    }

    boolean available() {
        if (whatsapp) return chat.available(SystemClock.elapsedRealtime())
                || (route != null && SystemClock.elapsedRealtime() < expires);
        return match.available(SystemClock.elapsedRealtime());
    }

    void screen(AccessibilityEvent event) {
        if (!whatsapp) return;
        String screen = String.valueOf(event.getClassName());
        if (screen.equals("com.whatsapp.Conversation")) {
            route = null;
            chat.enter(event.getWindowId());
            return;
        }
        if (screen.startsWith("com.whatsapp.") && !screen.equals("com.whatsapp.home.ui.HomeActivity")
                && !chat.inside(event.getWindowId())) chat.reset();
        if (settingsWindow < 0) return;
        if (!screen.startsWith("com.whatsapp.") || event.getWindowId() == settingsWindow) return;
        route = ForwardRoute.whatsapp(screen);
        expires = SystemClock.elapsedRealtime() + 60_000;
    }

    private String label(AccessibilityNodeInfo root, String id) {
        var names = root.findAccessibilityNodeInfosByViewId(WA + id);
        if (names.size() != 1) return null;
        var name = names.get(0);
        if (!name.isVisibleToUser() || name.isPassword() || name.isEditable() || name.isAccessibilityDataSensitive()
                || !owner.equals(String.valueOf(name.getPackageName()))) return null;
        var text = name.getText();
        return text == null || text.length() > 256 || text.toString().isBlank() ? null : token(text);
    }

    void captureHeader(AccessibilityNodeInfo root) {
        if (!whatsapp || !chat.inside(root.getWindowId())) return;
        String title = label(root, "conversation_contact_name");
        chat.header(root.getWindowId(), title);
    }

    private boolean chatRow(AccessibilityNodeInfo node) {
        if (!CHAT_ROW.equals(node.getViewIdResourceName()) || !"android.widget.LinearLayout".equals(String.valueOf(node.getClassName()))
                || !owner.equals(String.valueOf(node.getPackageName())) || !node.isVisibleToUser() || !node.isEnabled()
                || !node.isClickable() || node.isSelected() || node.isCheckable() || node.isEditable()
                || node.isPassword() || node.isAccessibilityDataSensitive()) return false;
        var parent = node.getParent();
        return parent != null && "android:id/list".equals(parent.getViewIdResourceName())
                && node.findAccessibilityNodeInfosByViewId(WA + "conversations_row_chevron").isEmpty()
                && node.findAccessibilityNodeInfosByViewId(WA + "contact_photo").size() == 1;
    }

    private Target whatsappTarget(AccessibilityNodeInfo root) {
        if (chat.inside(root.getWindowId())) {
            captureHeader(root);
            return null;
        }
        var containers = root.findAccessibilityNodeInfosByViewId(WA + "conversation_container");
        if (containers.size() != 1 || !containers.get(0).isVisibleToUser()) {
            if (chat.onList(root.getWindowId())) chat.reset();
            return settings(root);
        }
        route = null;
        var rows = containers.get(0).findAccessibilityNodeInfosByViewId(CHAT_ROW);
        if (rows.size() > 50) return null;
        var titles = new ArrayList<String>();
        for (var row : rows) {
            String title = label(row, "conversations_row_contact_name");
            titles.add(title == null ? "" : title);
        }
        int index = chat.list(root.getWindowId(), titles, SystemClock.elapsedRealtime());
        if (index < 0) return null;
        if (!chatRow(rows.get(index))) {
            SettingsForward.mark("Neron.Forward.rowRejected");
            return null;
        }
        var node = rows.get(index);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds.isEmpty() ? null : new Target(bounds, node);
    }

    private Target settings(AccessibilityNodeInfo root) {
        var tabs = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/settings_tab_host_container");
        if (tabs.size() != 1 || !tabs.get(0).isVisibleToUser()) {
            if (root.getWindowId() == settingsWindow) route = null;
            return null;
        }
        if (settingsWindow != root.getWindowId()) {
            settingsWindow = root.getWindowId();
            route = null;
        }
        if (route == null || !available()) return null;
        var rows = tabs.get(0).findAccessibilityNodeInfosByViewId(route);
        if (rows.size() != 1 || !permitted(rows.get(0))) return null;
        var node = rows.get(0);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds.isEmpty() ? null : new Target(bounds, node);
    }

    boolean replay(Target target) {
        if (!automatic || target == null || !available()) return false;
        var node = target.node();
        if (!node.refresh()) return false;
        if (whatsapp && CHAT_ROW.equals(node.getViewIdResourceName())) {
            if (!chatRow(node) || !chat.consume(node.getWindowId(), label(node, "conversations_row_contact_name"),
                    SystemClock.elapsedRealtime())) return false;
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        if (!permitted(node)) return false;
        if (whatsapp) {
            if (node.getWindowId() != settingsWindow || !route.equals(node.getViewIdResourceName())) return false;
            route = null;
        } else {
            if (node.getWindowId() != last.window()) return false;
            match.reset();
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private boolean permitted(AccessibilityNodeInfo node) {
        return owner.equals(String.valueOf(node.getPackageName())) && node.isEnabled() && node.isClickable()
                && node.isVisibleToUser() && !node.isEditable() && !node.isCheckable() && !node.isPassword()
                && !node.isAccessibilityDataSensitive() && ForwardRoute.navigation(owner,
                node.getViewIdResourceName(), String.valueOf(node.getClassName()));
    }

    Target scan(AccessibilityNodeInfo root) {
        if (whatsapp) return whatsappTarget(root);
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        var tree = new HandsTree(root, bounds, owner, 260, true);
        var items = tree.snapshot.items();
        var anchors = new HashSet<String>();
        var rows = new ArrayList<ForwardMatch.Row>();
        var targets = new ArrayList<Target>();
        String[] labels = new String[items.size()];
        boolean[] blocked = new boolean[items.size()];
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            var node = tree.nodes.get(index);
            if (node.isAccessibilityDataSensitive() || (item.edit() && item.focused()))
                throw new IllegalStateException();
            String text = item.text().isBlank() ? item.description() : item.text();
            boolean control = item.edit() || node.isCheckable();
            String label = control || text.isBlank() || text.length() > 180 ? null : token(text);
            if (label != null) anchors.add(label);
            for (int parent = index; parent >= 0; parent = items.get(parent).parent()) {
                blocked[parent] |= control;
                if (labels[parent] == null) labels[parent] = label;
                if (items.get(parent).click()) break;
            }
        }
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            if (!item.enabled() || !item.click() || blocked[index] || labels[index] == null) continue;
            var node = tree.nodes.get(index);
            if (automatic && !permitted(node)) continue;
            String identity = token(item.id() + "|" + item.role() + "|" + labels[index]);
            rows.add(new ForwardMatch.Row(node.hashCode(), identity, labels[index]));
            targets.add(new Target(item.rect(), node));
        }
        last = new ForwardMatch.Page(root.getWindowId(), anchors, rows);
        int index = match.observe(last, SystemClock.elapsedRealtime());
        if (index < 0) return null;
        Target result = targets.get(index);
        if (automatic && root.findAccessibilityNodeInfosByViewId(result.node().getViewIdResourceName()).size() != 1)
            return null;
        return result;
    }
}
