package net.skynes.neronos.localai;

import java.util.Arrays;
import java.util.List;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

public record LocalBenchmark(List<Sample> samples) {
    public static final String PROFILE = "NB1-CPU";
    public static final int PP = 128, TG = 32, RUNS = 5;

    public record Sample(long promptUs, long decodeUs, int threads) {
        public Sample {
            if (promptUs <= 0 || decodeUs <= 0 || promptUs > 600_000_000 || decodeUs > 600_000_000
                    || threads <= 0 || threads > 6) throw new IllegalArgumentException("invalid sample");
        }

        long totalUs() { return promptUs + decodeUs; }
    }

    public LocalBenchmark {
        samples = List.copyOf(samples);
        if (samples.size() != RUNS) throw new IllegalArgumentException("incomplete run");
    }

    private long[] sorted(ToLongFunction<Sample> metric) {
        return samples.stream().mapToLong(metric).sorted().toArray();
    }

    public double promptRate() { return PP * 1e6 / sorted(Sample::promptUs)[2]; }
    public double decodeRate() { return TG * 1e6 / sorted(Sample::decodeUs)[2]; }
    public long score() { return Math.round(3_600_000_000.0 / sorted(Sample::totalUs)[2]); }

    public double spreadPercent() {
        long[] times = sorted(Sample::totalUs);
        return 100.0 * (times[3] - times[1]) / times[2];
    }

    public boolean stable() {
        return spreadPercent() <= 25 && samples.stream().allMatch(sample -> sample.threads() == samples.get(0).threads());
    }

    public static String division(LocalModelSpec model, boolean powered) {
        return PROFILE + (powered ? "-AC-" : "-BAT-") + model.sha256Lower();
    }

    public String measurements() {
        return samples.stream().map(sample -> sample.promptUs() + "/" + sample.decodeUs() + "/" + sample.threads())
                .collect(Collectors.joining(","));
    }

    public static LocalBenchmark parseChallenge(String text, String division) {
        if (text.length() > 4096) throw new IllegalArgumentException("oversized card");
        String prefix = division + ":";
        String code = Arrays.stream(text.split("\\r?\\n")).map(String::trim)
                .filter(line -> line.startsWith(prefix)).findFirst().orElseThrow(IllegalArgumentException::new);
        String[] values = code.substring(prefix.length()).split(",", -1);
        if (values.length != RUNS) throw new IllegalArgumentException("incomplete card");
        LocalBenchmark result = new LocalBenchmark(Arrays.stream(values).map(value -> {
            if (!value.matches("[0-9]{1,9}/[0-9]{1,9}/[1-6]")) throw new IllegalArgumentException("bad sample");
            String[] parts = value.split("/");
            return new Sample(Long.parseLong(parts[0]), Long.parseLong(parts[1]), Integer.parseInt(parts[2]));
        }).collect(Collectors.toList()));
        if (!result.stable()) throw new IllegalArgumentException("unstable card");
        return result;
    }
}
