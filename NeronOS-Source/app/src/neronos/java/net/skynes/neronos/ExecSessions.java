package net.skynes.neronos;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class ExecSessions {
    static final List<String> FILTERS = List.of("sort", "uniq", "wc", "head", "tail", "base64", "sha256sum");
    private static final LinkedHashMap<String, ExecSessions> jobs = new LinkedHashMap<>();
    private static final java.util.concurrent.ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "NeronExecExpiry");
                thread.setDaemon(true);
                return thread;
            });
    private final String id = "exec-" + UUID.randomUUID();
    private final String program;
    private final java.lang.ref.WeakReference<Object> owner;
    private final StringBuilder input = new StringBuilder();
    private String state = "waiting";
    private String output = "";

    private ExecSessions(Object owner, String program) {
        this.owner = new java.lang.ref.WeakReference<>(owner);
        this.program = program;
    }

    static synchronized JsonObject call(Object owner, String name, JsonObject args) {
        if (owner == null) return null;
        if (name.equals("nos_exec_list")) {
            var result = new JsonObject();
            var list = new JsonArray();
            for (var job : jobs.values()) if (job.owner.get() == owner) list.add(job.snapshot(false));
            result.add("sessions", list);
            return result;
        }
        if (name.equals("nos_exec_session")) {
            String program = args.get("program").getAsString();
            String[] stages = program.split(" *[|] *", -1);
            if (stages.length > 4 || !FILTERS.containsAll(List.of(stages)) || jobs.size() >= 8) return null;
            var job = new ExecSessions(owner, program);
            jobs.put(job.id, job);
            timer.schedule(() -> expire(job.id), 60, TimeUnit.SECONDS);
            return job.snapshot(false);
        }
        var job = jobs.get(args.get("request_id").getAsString());
        if (job == null || job.owner.get() != owner) return null;
        switch (name) {
            case "nos_exec_stop" -> {
                jobs.remove(job.id);
                job.state = "closed";
                job.input.setLength(0);
                job.output = "";
            }
            case "nos_exec_write" -> {
                String text = args.get("text").getAsString();
                if (!job.state.equals("waiting") || job.input.length() + text.length() > 4096) return null;
                job.input.append(text);
                if (args.get("end").getAsString().equals("yes")) {
                    String value = job.input.toString();
                    for (String stage : job.program.split(" *[|] *")) {
                        if (value.length() > 4096) {
                            jobs.remove(job.id);
                            return null;
                        }
                        value = filter(stage, value);
                    }
                    job.output = value;
                    job.input.setLength(0);
                    job.state = "done";
                }
            }
            case "nos_exec_status", "nos_exec_read" -> { }
            default -> { return null; }
        }
        return job.snapshot(name.equals("nos_exec_read"));
    }

    private static synchronized void expire(String id) { jobs.remove(id); }

    private JsonObject snapshot(boolean read) {
        var data = new JsonObject();
        data.addProperty("request_id", id);
        data.addProperty("program", program);
        data.addProperty("phase", state);
        if (read && state.equals("done")) {
            int end = Math.min(output.length(), 4096);
            if (end > 0 && Character.isHighSurrogate(output.charAt(end - 1))) end--;
            data.addProperty("stdout", output.substring(0, end));
            data.addProperty("truncated", end < output.length());
        }
        return data;
    }

    static String filter(String program, String input) {
        if (input.length() > 4096) throw new IllegalArgumentException();
        var lines = java.util.Arrays.asList(input.split("\\R", -1));
        return switch (program) {
            case "sort" -> lines.stream().sorted().collect(java.util.stream.Collectors.joining("\n"));
            case "uniq" -> {
                var result = new java.util.ArrayList<String>();
                for (String line : lines) if (result.isEmpty() || !result.get(result.size() - 1).equals(line)) result.add(line);
                yield String.join("\n", result);
            }
            case "head" -> String.join("\n", lines.subList(0, Math.min(10, lines.size())));
            case "tail" -> String.join("\n", lines.subList(Math.max(0, lines.size() - 10), lines.size()));
            case "wc" -> lines.size() + " lines, " + input.getBytes(StandardCharsets.UTF_8).length + " bytes";
            case "base64" -> java.util.Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8));
            case "sha256sum" -> {
                try {
                    byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
                    yield String.format(java.util.Locale.ROOT, "%064x", new java.math.BigInteger(1, digest));
                } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
            }
            default -> throw new IllegalArgumentException();
        };
    }
}
