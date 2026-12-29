package com.f2p.neron.classes.device;

import java.util.List;
import java.util.Set;

final class ForwardMatch {
    record Row(int source, String identity, String label) {}
    record Page(int window, Set<String> anchors, List<Row> rows) {
        boolean resembles(Page other) {
            if (anchors.isEmpty() || other.anchors.isEmpty()) return false;
            long common = anchors.stream().filter(other.anchors::contains).count();
            return common * 4 >= 3L * Math.max(anchors.size(), other.anchors.size());
        }

        int unique(String identity) {
            int match = -1;
            for (int index = 0; index < rows.size(); index++) {
                if (!rows.get(index).identity.equals(identity)) continue;
                if (match >= 0) return -1;
                match = index;
            }
            return match;
        }
    }

    private Page origin;
    private Page destination;
    private String identity;
    private long clicked;

    boolean click(Page before, int window, Integer source, Set<String> labels, long now) {
        reset();
        if (before == null || before.window != window) return false;
        Row selected = null;
        for (Row row : before.rows) {
            if (source != null ? row.source != source : !labels.contains(row.label)) continue;
            if (selected != null) return false;
            selected = row;
        }
        if (selected == null || before.unique(selected.identity) < 0) return false;
        origin = before;
        identity = selected.identity;
        clicked = now;
        return true;
    }

    int observe(Page page, long now) {
        if (origin == null) return -1;
        long age = now - clicked;
        if (age < 0 || age >= 60_000 || (destination == null && age > 3_000)) {
            reset();
            return -1;
        }
        if (destination == null) {
            if (!origin.resembles(page) && !page.anchors.isEmpty() && page.unique(identity) < 0)
                destination = page;
            return -1;
        }
        return origin.window == page.window && origin.resembles(page) && !destination.resembles(page)
                ? page.unique(identity) : -1;
    }

    void reset() {
        origin = null;
        destination = null;
        identity = null;
    }

    boolean available(long now) {
        return destination != null && now >= clicked && now - clicked < 60_000;
    }
}
