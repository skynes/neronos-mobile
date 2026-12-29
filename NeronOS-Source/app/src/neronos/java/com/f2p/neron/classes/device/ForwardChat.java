package com.f2p.neron.classes.device;

import java.util.List;

final class ForwardChat {
    private int home = -1;
    private int conversation = -1;
    private List<String> before = List.of();
    private String selected;
    private String confirmed;
    private boolean tapped;
    private boolean mismatch;
    private long expires;

    void click(int window, String title) {
        if (window != home || home < 0) return;
        tapped = true;
        mismatch = false;
        selected = title;
        confirmed = null;
        conversation = -1;
    }

    void enter(int window) {
        if (window == home || window == conversation) return;
        if (conversation >= 0) tapped = false;
        conversation = window;
        confirmed = null;
    }

    boolean inside(int window) { return conversation >= 0 && conversation == window; }

    boolean onList(int window) { return home >= 0 && home == window; }

    void header(int window, String title) {
        if (!inside(window) || !tapped || mismatch || title == null || title.isBlank()) return;
        mismatch = (selected != null && !selected.equals(title))
                || (confirmed != null && !confirmed.equals(title)) || unique(before, title) < 0;
        confirmed = mismatch ? null : title;
    }

    int list(int window, List<String> titles, long now) {
        if (home != window) reset();
        home = window;
        if (conversation >= 0) {
            conversation = -1;
            tapped = false;
            selected = null;
            expires = now + 60_000;
        }
        before = List.copyOf(titles);
        return available(now) ? unique(titles, confirmed) : -1;
    }

    private static int unique(List<String> titles, String title) {
        int index = titles.indexOf(title);
        return index == titles.lastIndexOf(title) ? index : -1;
    }

    boolean available(long now) { return confirmed != null && conversation < 0 && now < expires; }

    boolean consume(int window, String title, long now) {
        if (!available(now) || window != home || !confirmed.equals(title) || unique(before, title) < 0) return false;
        click(window, title);
        return true;
    }

    void reset() {
        home = conversation = -1;
        before = List.of();
        selected = confirmed = null;
        mismatch = false;
        tapped = false;
        expires = 0;
    }
}
