package net.skynes.neronos;

import java.util.List;

final class DailySummary {
    record Counts(int total, int completed, int needsAttention) {}

    private DailySummary() {}

    static Counts count(List<TaskJournal.Event> events) {
        int completed = 0;
        int needsAttention = 0;
        for (TaskJournal.Event event : events) {
            if (event.result() == TaskJournal.Outcome.DONE
                    || event.result() == TaskJournal.Outcome.REQUESTED) completed++;
            else needsAttention++;
        }
        return new Counts(events.size(), completed, needsAttention);
    }
}
