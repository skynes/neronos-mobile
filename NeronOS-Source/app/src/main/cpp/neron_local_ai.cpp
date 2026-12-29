#include <android/log.h>
#include <jni.h>
#include <iomanip>
#include <memory>
#include <cmath>
#include <string>
#include <unistd.h>
#include <sched.h>
#include <algorithm>
#include <fstream>
#include <sstream>
#include <vector>
#include <sampling.h>

#include "logging.h"
#include "chat.h"
#include "common.h"
#include "llama.h"

template<class T>
static std::string join(const std::vector<T> &values, const std::string &delim) {
    std::ostringstream str;
    for (size_t i = 0; i < values.size(); i++) {
        str << values[i];
        if (i < values.size() - 1) { str << delim; }
    }
    return str.str();
}

/**
 * LLama resources: context, model, batch and sampler
 */
constexpr int   N_THREADS_MIN           = 2;
constexpr int   N_THREADS_MAX           = 6;
constexpr int   N_THREADS_HEADROOM      = 1;

constexpr int   DEFAULT_CONTEXT_SIZE    = 2048;
constexpr int   OVERFLOW_HEADROOM       = 4;
constexpr int   CONTEXT_LIMIT           = DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM;
constexpr int   RESPONSE_RESERVE        = 256;
constexpr int   PROMPT_PREFIX           = 64;
constexpr int   BATCH_SIZE              = 512;
constexpr float DEFAULT_SAMPLER_TEMP    = 0.3f;

static llama_model                      * g_model;
static llama_context                    * g_context;
static common_batch                       g_batch;
static common_chat_templates_ptr          g_chat_templates;
static common_sampler                   * g_sampler;
static std::string                        g_cpu_affinity_info = "CPU affinity: unavailable";

struct CpuAffinityGuard {
    cpu_set_t previous{};
    bool changed = false;
    int threads = 0;
    struct Cpu { int id; int capacity; };

    static std::vector<Cpu> topology() {
        const long configured = std::min<long>(CPU_SETSIZE, sysconf(_SC_NPROCESSORS_CONF));
        std::vector<Cpu> cpus;
        for (int id = 0; id < configured; ++id) {
            int capacity = 0;
            std::ifstream file("/sys/devices/system/cpu/cpu" + std::to_string(id) + "/cpu_capacity");
            if (file >> capacity && capacity > 0) cpus.push_back({id, capacity});
        }
        if (cpus.size() < 2) {
            cpus.clear();
            for (int id = 0; id < configured; ++id) {
                std::ifstream file("/sys/devices/system/cpu/cpu" + std::to_string(id) + "/cpufreq/cpuinfo_max_freq");
                int frequency = 0;
                if (file >> frequency && frequency > 0) cpus.push_back({id, frequency / 1000});
            }
        }
        std::stable_sort(cpus.begin(), cpus.end(), [](const Cpu &left, const Cpu &right) {
            return left.capacity > right.capacity;
        });
        return cpus;
    }

    explicit CpuAffinityGuard(llama_context *context = nullptr) {
        if (sched_getaffinity(0, sizeof(previous), &previous) != 0) return;
        const int allowed = CPU_COUNT(&previous);
        if (!allowed) return;
        threads = std::clamp(allowed - N_THREADS_HEADROOM, std::min(allowed, N_THREADS_MIN), N_THREADS_MAX);
        static const auto cpus = topology();
        cpu_set_t selected{};
        int peak = 0, count = 0;
        for (const Cpu &cpu : cpus) {
            if (!CPU_ISSET(cpu.id, &previous)) continue;
            if (cpu.capacity < peak * 90 / 100) {
                if (count >= 2) break;
                CPU_ZERO(&selected);
                count = 0;
            }
            if (count == 0) peak = cpu.capacity;
            CPU_SET(cpu.id, &selected);
            if (++count == N_THREADS_MAX) break;
        }
        if (count >= 2) {
            changed = count < allowed && sched_setaffinity(0, sizeof(selected), &selected) == 0;
            if (changed || count == allowed) threads = count >= 4 ? count - N_THREADS_HEADROOM : count;
        }
        if (context) {
            if (llama_n_threads(context) != threads) llama_set_n_threads(context, threads, threads);
            return;
        }
        const auto &active = changed ? selected : previous;
        std::ostringstream ids;
        for (int id = 0; id < CPU_SETSIZE; ++id) if (CPU_ISSET(id, &active)) {
            if (ids.tellp() > 0) ids << ',';
            ids << id;
        }
        g_cpu_affinity_info = "CPU affinity: [" + ids.str() + "]";
        LOGi("Using %d threads on CPUs [%s] for llama context", threads, ids.str().c_str());
    }

    ~CpuAffinityGuard() {
        if (changed) sched_setaffinity(0, sizeof(previous), &previous);
    }
};

static void reset_long_term_states(bool clear_kv_cache = true);
static void reset_short_term_states();

static void free_request_resources() {
    reset_long_term_states(false);
    reset_short_term_states();
    if (g_sampler) {
        common_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    g_chat_templates.reset();
    g_batch = common_batch();
    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
}

static void free_model_resources() {
    free_request_resources();
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeInit(JNIEnv *env, jobject /*unused*/, jstring nativeLibDir) {
    // Set llama log handler to Android
    llama_log_set(aichat_android_log_callback, nullptr);

    // CPU backend is statically linked into libllama. APK-native libraries are
    // intentionally kept unextracted for 16 KiB page-size support, so dynamic
    // directory enumeration cannot be used here.
    const auto *path_to_backend = env->GetStringUTFChars(nativeLibDir, 0);
    LOGi("Using statically linked CPU backend; native library dir: %s", path_to_backend);
    env->ReleaseStringUTFChars(nativeLibDir, path_to_backend);

    // Initialize backends
    llama_backend_init();
    LOGi("Backend initiated; Log handler set.");
}

extern "C"
JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeLoad(JNIEnv *env, jobject, jstring jmodel_path, jboolean short_job) {
    if (!jmodel_path) return 1;
    free_model_resources();
    llama_model_params model_params = llama_model_default_params();
    if (short_job) model_params.use_extra_bufts = false;

    const auto *model_path = env->GetStringUTFChars(jmodel_path, 0);
    LOGd("%s: Loading model from: \n%s\n", __func__, model_path);

    auto *model = llama_model_load_from_file(model_path, model_params);
    env->ReleaseStringUTFChars(jmodel_path, model_path);
    if (!model) {
        return 1;
    }
    g_model = model;
    return 0;
}

static llama_context *init_context(llama_model *model, const int n_ctx = DEFAULT_CONTEXT_SIZE) {
    if (!model) {
        LOGe("%s: model cannot be null", __func__);
        return nullptr;
    }

    // Prefer the high-capacity Tensor cores. Android may otherwise place one
    // llama worker on a little core, making the whole decode wait for it.
    CpuAffinityGuard affinity;
    const int online = static_cast<int>(std::max<long>(1, sysconf(_SC_NPROCESSORS_ONLN)));
    const int n_threads = affinity.threads > 0 ? affinity.threads
            : std::clamp(online - N_THREADS_HEADROOM, 1, N_THREADS_MAX);
    LOGi("%s: Using %d threads", __func__, n_threads);

    // Context parameters setup
    llama_context_params ctx_params = llama_context_default_params();
    const int trained_context_size = llama_model_n_ctx_train(model);
    if (n_ctx > trained_context_size) {
        LOGw("%s: Model was trained with only %d context size! Enforcing %d context size...",
             __func__, trained_context_size, n_ctx);
    }
    ctx_params.n_ctx = n_ctx;
    ctx_params.n_batch = BATCH_SIZE;
    ctx_params.n_ubatch = 128;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    auto *context = llama_init_from_model(g_model, ctx_params);
    if (context == nullptr) {
        LOGe("%s: llama_init_from_model() returned null)", __func__);
    }
    return context;
}

static common_sampler *new_sampler(float temp) {
    common_params_sampling sparams;
    sparams.temp = temp;
    return common_sampler_init(g_model, sparams);
}

extern "C"
JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativePrepare(JNIEnv * /*env*/, jobject /*unused*/) {
    if (!g_model) return 1;
    auto *context = init_context(g_model);
    if (!context) { return 1; }
    g_context = context;
    g_batch = common_batch(context);
    g_chat_templates = common_chat_templates_init(g_model, "");
    g_sampler = new_sampler(DEFAULT_SAMPLER_TEMP);
    if (!g_chat_templates || !g_sampler) {
        free_model_resources();
        return 1;
    }
    return 0;
}

static std::string get_backend() {
    std::vector<std::string> backends;
    for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
        auto *reg = ggml_backend_reg_get(i);
        std::string name = ggml_backend_reg_name(reg);
        if (name != "CPU") {
            backends.push_back(ggml_backend_reg_name(reg));
        }
    }
    return backends.empty() ? "CPU" : join(backends, ",");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeSystemInfo(JNIEnv *env, jobject /*unused*/) {
    std::string info = llama_print_system_info();
    info += "\n" + g_cpu_affinity_info;
    return env->NewStringUTF(info.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeBenchModel(JNIEnv *env, jobject /*unused*/, jint pp, jint tg,
                                                      jint pl, jint nr, jlongArray timings) {
    std::unique_ptr<llama_context, decltype(&llama_free)> owned(init_context(g_model, std::max(pp, tg)), llama_free);
    auto *context = owned.get();
    if (!context) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "benchmark context failed");
        return nullptr;
    }

    CpuAffinityGuard affinity(context);
    auto pp_avg = 0.0;
    auto tg_avg = 0.0;
    auto pp_std = 0.0;
    auto tg_std = 0.0;

    const uint32_t n_ctx = llama_n_ctx(context);
    LOGi("n_ctx = %d", n_ctx);

    int i, j;
    int nri;
    for (nri = 0; nri < nr; nri++) {
        LOGi("Benchmark prompt processing (pp = %d)", pp);

        common_batch batch(context);

        const int n_tokens = pp;
        for (i = 0; i < n_tokens; i++) {
            batch.add(0, i, 0, false);
        }

        batch.set_output(batch.size() - 1, true);
        llama_memory_clear(llama_get_memory(context), false);

        const auto t_pp_start = ggml_time_us();
        if (llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "benchmark prompt failed");
            return nullptr;
        }
        llama_synchronize(context);
        const auto t_pp_end = ggml_time_us();

        // bench text generation

        LOGi("Benchmark text generation (tg = %d)", tg);

        llama_memory_clear(llama_get_memory(context), false);
        const auto t_tg_start = ggml_time_us();
        for (i = 0; i < tg; i++) {
            batch.clear();
            for (j = 0; j < pl; j++) {
                batch.add(0, i, j, true);
            }

            if (llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "benchmark decode failed");
                return nullptr;
            }
        }
        llama_synchronize(context);
        const auto t_tg_end = ggml_time_us();

        if (timings) {
            const jlong values[] = {t_pp_end - t_pp_start, t_tg_end - t_tg_start, llama_n_threads(context)};
            env->SetLongArrayRegion(timings, 0, 3, values);
            return nullptr;
        }

        llama_memory_clear(llama_get_memory(context), false);

        const auto t_pp = double(t_pp_end - t_pp_start) / 1000000.0;
        const auto t_tg = double(t_tg_end - t_tg_start) / 1000000.0;

        const auto speed_pp = double(pp) / t_pp;
        const auto speed_tg = double(pl * tg) / t_tg;

        pp_avg += speed_pp;
        tg_avg += speed_tg;

        pp_std += speed_pp * speed_pp;
        tg_std += speed_tg * speed_tg;

        LOGi("pp %f t/s, tg %f t/s", speed_pp, speed_tg);
    }

    pp_avg /= double(nr);
    tg_avg /= double(nr);

    if (nr > 1) {
        pp_std = sqrt(pp_std / double(nr - 1) - pp_avg * pp_avg * double(nr) / double(nr - 1));
        tg_std = sqrt(tg_std / double(nr - 1) - tg_avg * tg_avg * double(nr) / double(nr - 1));
    } else {
        pp_std = 0;
        tg_std = 0;
    }

    char model_desc[128];
    llama_model_desc(g_model, model_desc, sizeof(model_desc));

    const auto model_size = double(llama_model_size(g_model)) / 1024.0 / 1024.0 / 1024.0;
    const auto model_n_params = double(llama_model_n_params(g_model)) / 1e9;

    const auto backend = get_backend();
    std::stringstream result;
    result << std::setprecision(3);
    result << "| model | size | params | backend | test | t/s |\n";
    result << "| --- | --- | --- | --- | --- | --- |\n";
    result << "| " << model_desc << " | " << model_size << "GiB | " << model_n_params << "B | "
           << backend << " | pp " << pp << " | " << pp_avg << " Ã‚Â± " << pp_std << " |\n";
    result << "| " << model_desc << " | " << model_size << "GiB | " << model_n_params << "B | "
           << backend << " | tg " << tg << " | " << tg_avg << " Ã‚Â± " << tg_std << " |\n";
    return env->NewStringUTF(result.str().c_str());
}


/**
 * Completion loop's long-term states:
 * - chat management
 * - position tracking
 */
constexpr const char *ROLE_SYSTEM       = "system";
constexpr const char *ROLE_USER         = "user";
constexpr const char *ROLE_ASSISTANT    = "assistant";

static std::vector<common_chat_msg> chat_msgs;
static llama_pos system_prompt_position;
static llama_pos current_position;

static void reset_long_term_states(const bool clear_kv_cache) {
    chat_msgs.clear();
    system_prompt_position = 0;
    current_position = 0;

    if (clear_kv_cache)
        llama_memory_clear(llama_get_memory(g_context), false);
}

static bool shift_context(int n_discard) {
    auto memory = llama_get_memory(g_context);
    if (n_discard <= 0 || n_discard > current_position - system_prompt_position ||
        !llama_memory_can_shift(memory)) return false;
    LOGi("%s: Discarding %d tokens", __func__, n_discard);
    if (!llama_memory_seq_rm(memory, 0, system_prompt_position, system_prompt_position + n_discard)) return false;
    llama_memory_seq_add(memory, 0, system_prompt_position + n_discard, current_position, -n_discard);
    current_position -= n_discard;
    LOGi("%s: Context shifting done! Current position: %d", __func__, current_position);
    return true;
}

static std::string chat_add_and_format(const std::string &role, const std::string &content) {
    common_chat_msg new_msg;
    new_msg.role = role;
    new_msg.content = content;
    auto formatted = common_chat_format_single(
            g_chat_templates.get(), chat_msgs, new_msg, role == ROLE_USER, /* use_jinja */ false);
    chat_msgs.push_back(new_msg);
    return formatted;
}

/**
 * Completion loop's short-term states:
 * - token chars caching
 * - current assistant message being generated
 */
static int remaining_tokens;
static std::string cached_token_chars;
static std::ostringstream assistant_ss;

static void reset_short_term_states() {
    remaining_tokens = 0;
    cached_token_chars.clear();
    assistant_ss.str("");
}

static int decode_tokens_in_batches(
        llama_context *context,
        common_batch &batch,
        const llama_tokens &tokens,
        const llama_pos start_pos,
        const bool compute_last_logit = false) {
    if (start_pos < 0 || start_pos > CONTEXT_LIMIT || tokens.size() > size_t(CONTEXT_LIMIT - start_pos)) return 1;
    CpuAffinityGuard affinity(context);
    // Process tokens in batches using the global batch
    LOGd("%s: Decode %d tokens starting at position %d", __func__, (int) tokens.size(), start_pos);
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        const int cur_batch_size = std::min((int) tokens.size() - i, BATCH_SIZE);
        batch.clear();
        LOGv("%s: Preparing a batch size of %d starting at: %d", __func__, cur_batch_size, i);

        // Add tokens to the batch with proper positions
        for (int j = 0; j < cur_batch_size; j++) {
            const llama_token token_id = tokens[i + j];
            const llama_pos position = start_pos + i + j;
            const bool want_logit = compute_last_logit && (i + j == tokens.size() - 1);
            batch.add(token_id, position, 0, want_logit);
        }

        // Decode this batch
        const int decode_result = llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (decode_result) {
            LOGe("%s: llama_decode failed w/ %d", __func__, decode_result);
            return 1;
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeProcessSystemPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring jsystem_prompt
) {
    // Reset long-term & short-term states
    reset_long_term_states();
    reset_short_term_states();
    common_sampler_reset(g_sampler);

    // Obtain system prompt from JEnv
    const auto *system_prompt = env->GetStringUTFChars(jsystem_prompt, nullptr);
    std::string formatted_system_prompt(system_prompt);

    // Format system prompt if applicable
    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        formatted_system_prompt = chat_add_and_format(ROLE_SYSTEM, system_prompt);
    }
    env->ReleaseStringUTFChars(jsystem_prompt, system_prompt);

    // Tokenize system prompt
    const auto system_tokens = common_tokenize(g_context, formatted_system_prompt,
                                               has_chat_template, has_chat_template);

    // Handle context overflow
    const int max_batch_size = CONTEXT_LIMIT - 2;
    if ((int) system_tokens.size() > max_batch_size) {
        LOGe("%s: System prompt too long for context! %d tokens, max: %d",
             __func__, (int) system_tokens.size(), max_batch_size);
        return 1;
    }

    // Decode system tokens in batches
    if (decode_tokens_in_batches(g_context, g_batch, system_tokens, current_position)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    // Update position
    system_prompt_position = current_position = (int) system_tokens.size();
    return 0;
}

static void compact_prompt(llama_tokens &tokens, int capacity) {
    constexpr int keep = 8;
    const auto *vocab = llama_model_get_vocab(g_model);
    size_t write = 0;
    for (size_t begin = 0; begin < tokens.size();) {
        size_t end = begin + 1;
        while (end < tokens.size() && tokens[end] == tokens[begin]) ++end;
        const size_t count = end - begin;
        if (count >= 128 && !llama_vocab_is_control(vocab, tokens[begin])) {
            const auto marker = common_tokenize(g_context, "\n[" + std::to_string(count - 2 * keep) +
                    " repeated tokens omitted]\n", false, false);
            if (marker.size() + 2 * keep < count) {
                const auto repeated = tokens[begin];
                std::fill_n(tokens.begin() + write, keep, repeated);
                write += keep;
                std::copy(marker.begin(), marker.end(), tokens.begin() + write);
                write += marker.size();
                std::fill_n(tokens.begin() + write, keep, repeated);
                write += keep;
                begin = end;
                continue;
            }
        }
        while (begin < end) tokens[write++] = tokens[begin++];
    }
    tokens.resize(write);
    if (tokens.size() > size_t(capacity)) {
        const auto marker = common_tokenize(g_context, "\n[...]\n", false, false);
        const auto suffix = capacity - PROMPT_PREFIX - marker.size();
        tokens.erase(tokens.begin() + PROMPT_PREFIX, tokens.end() - suffix);
        tokens.insert(tokens.begin() + PROMPT_PREFIX, marker.begin(), marker.end());
    }
}

extern "C"
JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeProcessUserPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring juser_prompt,
        jint n_predict,
        jboolean allow_trim
) {
    // Reset short-term states
    reset_short_term_states();

    // Obtain and tokenize user prompt
    const auto *const user_prompt = env->GetStringUTFChars(juser_prompt, nullptr);
    std::string formatted_user_prompt(user_prompt);

    // Format user prompt if applicable
    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        formatted_user_prompt = chat_add_and_format(ROLE_USER, user_prompt);
    }
    env->ReleaseStringUTFChars(juser_prompt, user_prompt);

    // Decode formatted user prompts
    auto user_tokens = common_tokenize(g_context, formatted_user_prompt, has_chat_template, has_chat_template);

    const int reserve = std::min(n_predict, RESPONSE_RESERVE);
    const int capacity = CONTEXT_LIMIT - system_prompt_position - reserve;
    if (user_tokens.empty() || capacity <= 0) return 1;
    if (user_tokens.size() > size_t(capacity)) {
        if (!allow_trim || capacity < 2 * PROMPT_PREFIX) return 1;
        const auto original = user_tokens.size();
        compact_prompt(user_tokens, capacity);
        LOGi("Prompt budget: %zu -> %zu, reserve %d", original, user_tokens.size(), reserve);
    }
    const int excess = current_position + int(user_tokens.size()) + reserve - CONTEXT_LIMIT;
    if (excess > 0 && !shift_context(excess)) return 1;

    // Decode user tokens in batches
    if (decode_tokens_in_batches(g_context, g_batch, user_tokens, current_position, true)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    // Update position using the number of tokens actually decoded. The input may
    // have been truncated to fit the context; counting the original size would
    // make generation stop too early and desynchronise the KV cache.
    current_position += static_cast<llama_pos>(user_tokens.size());
    remaining_tokens = n_predict;
    return 0;
}

static jint sample_choice(jint count, bool allow_stop) {
    try {
        common_params_sampling params;
        params.temp = 0.0f;
        const std::string digits = allow_stop ? "012345678" : "12345678";
        params.grammar = common_grammar(COMMON_GRAMMAR_TYPE_USER, "root ::= [" + digits.substr(0, count + (allow_stop ? 1 : 0)) + "]\n");
        std::unique_ptr<common_sampler, decltype(&common_sampler_free)> sampler(
                common_sampler_init(g_model, params), common_sampler_free);
        if (!sampler) return -1;
        const auto token = common_sampler_sample(sampler.get(), g_context, -1, true);
        const auto piece = common_token_to_piece(g_context, token);
        if (piece.size() != 1 || piece[0] < (allow_stop ? '0' : '1') || piece[0] > '0' + count) return -1;
        return piece[0] - '0';
    } catch (const std::exception &) {
        return -1;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeField(JNIEnv *, jobject, jint count) {
    if (!g_model || !g_context || count < 1 || count > 8) return -1;
    return sample_choice(count, true);
}

extern "C" JNIEXPORT jint JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeChoose(JNIEnv *env, jobject, jstring prompt, jint count, jboolean allow_stop) {
    if (!g_model || !g_context || count < 1 || count > 3) return -1;
    try {
        reset_long_term_states();
        reset_short_term_states();
        const auto *chars = env->GetStringUTFChars(prompt, nullptr);
        if (!chars) return -1;
        std::string text(chars);
        env->ReleaseStringUTFChars(prompt, chars);
        const auto tokens = common_tokenize(g_context, text, true, false);
        if (tokens.empty() || tokens.size() > DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM) return -1;
        if (decode_tokens_in_batches(g_context, g_batch, tokens, 0, true)) return -1;
        current_position = tokens.size();
        return sample_choice(count, allow_stop);
    } catch (const std::exception &) {
        return -1;
    }
}

static bool is_valid_utf8(const char *string) {
    if (!string) { return true; }

    const auto *bytes = (const unsigned char *) string;
    int num;

    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) {
            // U+0000 to U+007F
            num = 1;
        } else if ((*bytes & 0xE0) == 0xC0) {
            // U+0080 to U+07FF
            num = 2;
        } else if ((*bytes & 0xF0) == 0xE0) {
            // U+0800 to U+FFFF
            num = 3;
        } else if ((*bytes & 0xF8) == 0xF0) {
            // U+10000 to U+10FFFF
            num = 4;
        } else {
            return false;
        }

        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) {
                return false;
            }
            bytes += 1;
        }
    }
    return true;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeGenerateNextToken(
        JNIEnv *env,
        jobject /*unused*/
) {
    if (remaining_tokens <= 0) {
        LOGi("STOP: token budget exhausted");
        return nullptr;
    }
    CpuAffinityGuard affinity(g_context);
    if (current_position >= CONTEXT_LIMIT && !shift_context((current_position - system_prompt_position) / 2)) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "context shift failed");
        return nullptr;
    }

    // Sample next token
    const auto new_token_id = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, new_token_id, true);

    // Populate the batch with new token, then decode
    g_batch.clear();
    g_batch.add(new_token_id, current_position, 0, true);
    if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) {
        LOGe("%s: llama_decode() failed for generated token", __func__);
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "token decode failed");
        return nullptr;
    }

    // Update position
    current_position++;
    --remaining_tokens;

    // Stop if next token is EOG
    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), new_token_id)) {
        LOGd("id: %d,\tIS EOG!\nSTOP.", new_token_id);
        chat_add_and_format(ROLE_ASSISTANT, assistant_ss.str());
        return nullptr;
    }

    // If not EOG, convert to text
    auto new_token_chars = common_token_to_piece(g_context, new_token_id);
    cached_token_chars += new_token_chars;

    // Create and return a valid UTF-8 Java string
    jstring result = nullptr;
    if (is_valid_utf8(cached_token_chars.c_str())) {
        result = env->NewStringUTF(cached_token_chars.c_str());

        assistant_ss << cached_token_chars;
        cached_token_chars.clear();
    } else {
        LOGv("id: %d,\tappend to cache", new_token_id);
        result = env->NewStringUTF("");
    }
    return result;
}


extern "C"
JNIEXPORT void JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativePark(JNIEnv *, jobject) {
    free_request_resources();
}

extern "C"
JNIEXPORT void JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeUnload(JNIEnv * /*unused*/, jobject /*unused*/) {
    free_model_resources();
}

extern "C"
JNIEXPORT void JNICALL
Java_net_skynes_neronos_localai_LocalInferenceEngine_nativeShutdown(JNIEnv *, jclass) {
    free_model_resources();
    llama_backend_free();
}



