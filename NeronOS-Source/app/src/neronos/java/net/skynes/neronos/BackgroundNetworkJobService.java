package net.skynes.neronos;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs network rules; Wi-Fi rules are claimed only while Wi-Fi is the active transport. */
public final class BackgroundNetworkJobService extends JobService {
    static final int JOB_ID = 0x4e524e;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    @Override public boolean onStartJob(JobParameters params) {
        WORK.execute(() -> {
            boolean reschedule = false;
            try {
                List<BackgroundRuleStore.Rule> rules = BackgroundRuleStore.claimNetwork(this);
                for (BackgroundRuleStore.Rule rule : rules) {
                    BackgroundRuleExecutor.execute(this, rule);
                }
                reschedule = rules.isEmpty() && BackgroundRuleStore.hasPendingNetwork(this);
            } finally {
                jobFinished(params, reschedule);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        // A claimed rule is deliberately not replayed. The executor is bounded and read-only.
        return false;
    }
}
