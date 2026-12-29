package net.skynes.neronos;

import net.skynes.neronos.localai.LocalModelSpec;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static net.skynes.neronos.localai.LocalModelCatalog.QWEN25_15B;
import static net.skynes.neronos.localai.LocalModelCatalog.QWEN3_06B;
import static net.skynes.neronos.localai.LocalModelCatalog.QWEN3_17B;

final class LocalChatRouter {
    private static final List<LocalModelSpec> FAST = List.of(QWEN3_06B, QWEN25_15B, QWEN3_17B);
    private static final List<LocalModelSpec> TEXT = List.of(QWEN25_15B, QWEN3_17B, QWEN3_06B);
    private static final List<LocalModelSpec> ANALYSIS = List.of(QWEN3_17B, QWEN25_15B, QWEN3_06B);
    private static final Pattern TRANSFORM = words(
            "json|csv|переведи|перевести|извлеки|выдели|сократи|перепиши|translate|extract|rewrite|summarize");
    private static final Pattern REASON = words(
            "сравни|проанализируй|план|вычисли|рассчитай|посчитай|реши|compare|analyze|plan|calculate|solve");
    private static final Pattern MATH = Pattern.compile("\\d\\s*[-+*/×÷]\\s*\\d");
    private static final Pattern REFERENCE = words("он|она|они|оно|его|её|ее|их|ему|ней|нём|них|этот|эту|это|того|выше|предыдущ\\p{L}*|продолжи|уточни|подробнее|it|its|that|those|them|they|previous|above|continue|elaborate");
    private static final Pattern FOLLOW_UP = Pattern.compile("(?iu)^(?:а |ещё |еще |и ещё |what about |how about |and |then |(?:почему|зачем|как|why|how)[?!]*$)");
    private static final Pattern FACT = Pattern.compile("(?iu)^(?:назови|укажи|кто|где|когда|что такое|како[йея]|name|what is|who is|where is|when is|give me)\\s");
    private static final Pattern ENGLISH = Pattern.compile("(?iu)^(?:переведи (?:на английский(?: язык)?|на английском)|translate (?:into|to) English)\\s*:\\s*(.+)");
    private static final Pattern TRANSLATION = Pattern.compile("(?iu)^(?:переведи на|translate (?:into|to)) [^:]{2,48}:\\s*(.+)");

    private static String sourceText(String source) {
        return source.replaceFirst("(?iu)[.!]?\\s+(?:только (?:одно )?слово|одним словом|one word(?: only)?)[.!]?$", "").strip();
    }

    private static final Pattern REMEMBER = words("запомни|меня зовут|мой|моя|моё|предпочитаю|remember|my|i prefer");
    private static final Pattern TERM = Pattern.compile("[\\p{L}\\d]{3,}");
    private static final Set<String> COMMON = Set.of("the", "and", "what", "was", "that", "this", "one", "word",
            "only", "please", "just", "как", "что", "какой", "был", "была", "только", "слово", "ответь", "это");

    private static Set<String> terms(String text) {
        var result = new HashSet<String>();
        var matcher = TERM.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String term = matcher.group();
            if (!COMMON.contains(term)) result.add(term.length() > 6 ? term.substring(0, 6) : term);
        }
        return result;
    }

    static String history(List<DragonThread.Turn> turns) {
        return history(turns, "");
    }

    static String history(List<DragonThread.Turn> turns, String question) {
        return history(turns, question, 3000);
    }

    private static String history(List<DragonThread.Turn> turns, String question, int budget) {
        StringBuilder context = new StringBuilder();
        int index = turns.size() - 1;
        for (; index >= 0; index--) {
            var turn = turns.get(index);
            String pair = "User: " + excerpt(turn.question(), 900) + "\nAssistant: "
                    + excerpt(turn.reply(), budget == 3000 ? 1500 : 1360) + "\n";
            if (context.length() + pair.length() > budget) break;
            context.insert(0, pair);
        }
        if (index < 0 || question.isBlank()) return context.toString();
        if (budget == 3000) return history(turns, question, 2300);
        var query = terms(question);
        int best = 0;
        DragonThread.Turn match = null;
        for (; index >= 0; index--) {
            var turn = turns.get(index);
            var keywords = terms(turn.question());
            keywords.retainAll(query);
            int score = keywords.size() * 3 + (REMEMBER.matcher(turn.question()).find() ? 2 : 0);
            var reply = terms(turn.reply());
            reply.retainAll(query);
            score += Math.min(2, reply.size());
            if (score > best) {
                best = score;
                match = turn;
            }
        }
        if (match != null) {
            String older = "Earlier user: " + excerpt(match.question(), 420) + "\nEarlier assistant: "
                    + excerpt(match.reply(), 200) + "\n";
            context.insert(0, older);
        }
        return context.toString();
    }

    private static String excerpt(String text, int limit) {
        if (text.length() <= limit) return text;
        int half = limit / 2;
        int start = text.length() - half;
        return text.substring(0, Character.isLowSurrogate(text.charAt(half)) ? half - 1 : half)
                + "…" + text.substring(Character.isLowSurrogate(text.charAt(start)) ? start + 1 : start);
    }

    static boolean textOnly(String history, String text) {
        return TRANSFORM.matcher(text).find() || (!history.isEmpty() && (REFERENCE.matcher(text).find()
                || FOLLOW_UP.matcher(text).find()));
    }

    static String prompt(String history, String text) {
        if (!history.isEmpty()) return "Conversation so far:\n" + history + "\nUser: " + text;
        var translation = ENGLISH.matcher(text);
        if (!translation.matches()) return text;
        String source = sourceText(translation.group(1));
        return "Translate into English. Output only the translation: " + source;
    }
    static final String CLASSIFY = "Classify the request. Reply 0 for casual chat, 1 for translation or data extraction, 2 for math or planning.";

    interface Classifier { int classify() throws IOException, InterruptedException; }
    interface Generator { String generate(LocalModelSpec model) throws Exception; }
    record Answer(LocalModelSpec model, String text) {}

    private LocalChatRouter() {}

    private static Pattern words(String alternatives) {
        return Pattern.compile("(?iu)(?<![\\p{L}\\d_])(?:" + alternatives + ")(?![\\p{L}\\d_])");
    }

    static Answer answer(String text, Predicate<LocalModelSpec> ready, Classifier classifier,
                         Generator generator) throws Exception {
        return answer(text, null, ready, classifier, generator);
    }

    static Answer answer(String text, LocalModelSpec previous, Predicate<LocalModelSpec> ready,
                         Classifier classifier, Generator generator) throws Exception {
        return answer(text, previous, null, ready, classifier, generator, null);
    }

    static Answer answer(String text, LocalModelSpec previous, LocalModelSpec warm, Predicate<LocalModelSpec> ready,
                         Classifier classifier, Generator generator, Generator retry) throws Exception {
        checkCancelled();
        var available = FAST.stream().filter(ready).toList();
        if (available.isEmpty()) throw new IOException("no local model available");
        List<LocalModelSpec> order = FAST;
        if (TRANSFORM.matcher(text).find()) order = TEXT;
        else if (REASON.matcher(text).find() || MATH.matcher(text).find()) order = ANALYSIS;
        else if (previous != null && available.contains(previous)) {
            order = previous.equals(QWEN3_17B) ? ANALYSIS : previous.equals(QWEN3_06B) ? FAST : TEXT;
        } else if (FACT.matcher(text).find() || text.length() > 240 || (text.length() <= 24 && text.endsWith("?"))) order = TEXT;
        else if (text.length() > 24 && warm != null && available.contains(warm) && !warm.equals(QWEN3_06B)) {
            order = warm.equals(QWEN3_17B) ? ANALYSIS : TEXT;
        } else if (text.length() > 24 && available.size() > 1 && available.contains(QWEN3_06B)) {
            try {
                order = switch (classifier.classify()) {
                    case 1 -> TEXT;
                    case 2 -> ANALYSIS;
                    default -> FAST;
                };
            } catch (IOException unavailable) {
                available = available.stream().filter(model -> !model.equals(QWEN3_06B)).toList();
            }
        }
        IOException failure = null;
        int attempts = 0;
        for (var model : order) {
            if (!available.contains(model)) continue;
            checkCancelled();
            try {
                String reply = AgentChat.visibleReply(generator.generate(model));
                checkCancelled();
                if (!reply.isBlank()) {
                    var first = new Answer(model, reply);
                    if (retry == null || attempts != 0 || !weak(text, reply)) return first;
                    return improve(text, first, available, ready, retry);
                }
                failure = new IOException("empty local response");
            } catch (IOException unavailable) {
                failure = unavailable;
            }
            if (++attempts == 2) break;
        }
        throw failure == null ? new IOException("no local model available") : failure;
    }

    private static Answer improve(String text, Answer first, List<LocalModelSpec> available,
                                  Predicate<LocalModelSpec> ready, Generator retry) throws Exception {
        for (var stronger : ANALYSIS) {
            if (stronger.equals(first.model())) break;
            if (!available.contains(stronger) || !ready.test(stronger)) continue;
            checkCancelled();
            try {
                String second = AgentChat.visibleReply(retry.generate(stronger));
                checkCancelled();
                if (!second.isBlank() && !weak(text, second)) return new Answer(stronger, second);
            } catch (IOException | IllegalStateException unavailable) {
                if (unavailable instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
                checkCancelled();
            }
            break;
        }
        return first;
    }

    private static final Pattern SINGLE = words("one (?:russian |english )?word|одним словом|одно слово");
    private static final Pattern SINGLE_NUMBER = words("только число|only (?:a |the )?number|number only");
    private static final Pattern LOOP = Pattern.compile("(?is)(.{8,80}?)\\1{3,}");
    private static final Pattern JSON_ONLY = words("only json|json only|только json|строго json");

    static boolean weak(String text, String reply) {
        var translation = TRANSLATION.matcher(text);
        if (translation.matches() && sourceText(translation.group(1)).replaceFirst("[.!?]+$", "")
                .equalsIgnoreCase(reply.replaceFirst("[.!?]+$", ""))) return true;
        if (LOOP.matcher(reply).find() || reply.contains("<think>") || reply.contains("<|im_start|>")) return true;
        if (SINGLE.matcher(text).find() && reply.matches("(?s).*\\s+.*")) return true;
        if (SINGLE_NUMBER.matcher(text).find() && !reply.matches("[-+−]?\\d+(?:[.,]\\d+)?")) return true;
        if (JSON_ONLY.matcher(text).find()) {
            try {
                var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(reply));
                reader.setStrictness(com.google.gson.Strictness.STRICT);
                reader.skipValue();
                return reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT;
            } catch (IOException | IllegalStateException malformed) {
                return true;
            }
        }
        return false;
    }

    static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
