/* Adapted from llama.cpp examples/llama.android/lib/src/main/cpp/ai_chat.cpp
   Copyright (c) 2023-2026 The ggml authors, MIT License (see THIRD_PARTY_NOTICES.md) */
#include <android/log.h>
#include <jni.h>
#include <iomanip>
#include <cmath>
#include <string>
#include <sstream>
#include <vector>
#include <unistd.h>
#include <atomic>
#include <algorithm>
#include <sampling.h>

#include "logging.h"
#include "chat.h"
#include "common.h"
#include "llama.h"
#include "ggml.h"

template<class T>
static std::string join(const std::vector<T> &values, const std::string &delim) {
    std::ostringstream str;
    for (size_t i = 0; i < values.size(); i++) {
        str << values[i];
        if (i < values.size() - 1) { str << delim; }
    }
    return str.str();
}

constexpr int   N_THREADS_MIN           = 2;
constexpr int   N_THREADS_MAX           = 4;
constexpr int   OVERFLOW_HEADROOM       = 8;
constexpr int   BATCH_SIZE              = 512;
constexpr int   UBATCH_SIZE             = 256;
constexpr float DEFAULT_SAMPLER_TEMP    = 0.7f;

static int g_n_ctx = 4096;
static int g_n_threads = 4;
static float g_temp = 0.7f;
static float g_top_p = 0.95f;
static int g_top_k = 40;
static float g_rep_penalty = 1.1f;

static llama_model                      * g_model = nullptr;
static llama_context                    * g_context = nullptr;
static common_batch                       g_batch;
static common_chat_templates_ptr          g_chat_templates;
static common_sampler                   * g_sampler = nullptr;
static std::atomic<bool>                  g_cancel{false};

extern "C"
JNIEXPORT void JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeInit(JNIEnv *env, jobject /*unused*/, jstring nativeLibDir) {
    llama_log_set(aichat_android_log_callback, nullptr);
    if (nativeLibDir) {
        const auto *path_to_backend = env->GetStringUTFChars(nativeLibDir, 0);
        LOGi("Loading backends from %s", path_to_backend);
        ggml_backend_load_all_from_path(path_to_backend);
        env->ReleaseStringUTFChars(nativeLibDir, path_to_backend);
    }
    llama_backend_init();
    LOGi("Backend initiated; Log handler set.");
}

static void free_sampler() {
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
}

static void free_context() {
    if (g_context) { llama_free(g_context); g_context = nullptr; }
}

static void free_model() {
    free_sampler();
    free_context();
    g_chat_templates.reset();
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeLoad(JNIEnv *env, jobject, jstring jmodel_path) {
    try {
        free_model();
        llama_model_params model_params = llama_model_default_params();
        model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
        model_params.check_tensors = false;

        const auto *model_path = env->GetStringUTFChars(jmodel_path, 0);
        LOGi("%s: Loading model from: %s", __func__, model_path);
        auto *model = llama_model_load_from_file(model_path, model_params);
        env->ReleaseStringUTFChars(jmodel_path, model_path);
        if (!model) {
            LOGe("llama_model_load_from_file returned null");
            return 1;
        }
        g_model = model;
        return 0;
    } catch (const std::exception &e) {
        LOGe("nativeLoad exception: %s", e.what());
        free_model();
        return 2;
    } catch (...) {
        free_model();
        return 3;
    }
}

static llama_context *init_context(llama_model *model, const int n_ctx) {
    if (!model) return nullptr;
    const int n_threads = std::max(1, std::min(g_n_threads, 16));
    llama_context_params ctx_params = llama_context_default_params();
    const int trained_context_size = llama_model_n_ctx_train(model);
    if (trained_context_size > 0 && n_ctx > trained_context_size) {
        LOGw("Model trained ctx=%d, requested=%d", trained_context_size, n_ctx);
    }
    ctx_params.n_ctx = n_ctx;
    ctx_params.n_batch = BATCH_SIZE;
    ctx_params.n_ubatch = UBATCH_SIZE;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    ctx_params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    // Quantized KV cache saves ~50% KV memory for large Qwen / Unsloth contexts.
    if (n_ctx >= 8192) {
        ctx_params.type_k = GGML_TYPE_Q8_0;
        ctx_params.type_v = GGML_TYPE_Q8_0;
    }
    auto *context = llama_init_from_model(model, ctx_params);
    if (context == nullptr) {
        LOGe("llama_init_from_model() returned null");
    }
    return context;
}

static common_sampler *new_sampler(float temp, float topP, int topK, float repPenalty) {
    common_params_sampling sparams;
    sparams.temp = temp;
    sparams.top_p = topP;
    sparams.top_k = topK;
    sparams.min_p = 0.0f;
    sparams.penalty_repeat = repPenalty;
    sparams.penalty_last_n = 64;
    return common_sampler_init(g_model, sparams);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeSetSampling(JNIEnv *, jobject, jfloat temp, jfloat topP, jint topK, jfloat penaltyRepeat) {
    g_temp = std::max(0.0f, std::min(temp, 2.0f));
    g_top_p = std::max(0.05f, std::min(topP, 1.0f));
    g_top_k = std::max(0, std::min(topK, 500));
    g_rep_penalty = std::max(1.0f, std::min(penaltyRepeat, 2.0f));
    if (g_model && g_sampler) {
        free_sampler();
        g_sampler = new_sampler(g_temp, g_top_p, g_top_k, g_rep_penalty);
    }
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativePrepare(JNIEnv *, jobject, jint n_ctx, jint n_threads) {
    try {
        if (!g_model) return 4;
        g_n_ctx = std::max(512, std::min(n_ctx, 65536));
        g_n_threads = std::max(1, std::min(n_threads, 16));
        free_sampler();
        free_context();
        auto *context = init_context(g_model, g_n_ctx);
        if (!context) return 1;
        g_context = context;
        g_batch = common_batch(context);
        g_chat_templates = common_chat_templates_init(g_model, "");
        g_sampler = new_sampler(g_temp, g_top_p, g_top_k, g_rep_penalty);
        return 0;
    } catch (const std::exception &e) {
        LOGe("nativePrepare exception: %s", e.what());
        free_context();
        return 2;
    } catch (...) {
        free_context();
        return 3;
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeSystemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

constexpr const char *ROLE_SYSTEM    = "system";
constexpr const char *ROLE_USER      = "user";
constexpr const char *ROLE_ASSISTANT = "assistant";

static std::vector<common_chat_msg> chat_msgs;
static llama_pos system_prompt_position = 0;
static llama_pos current_position = 0;

static void reset_long_term_states(const bool clear_kv_cache = true) {
    chat_msgs.clear();
    system_prompt_position = 0;
    current_position = 0;
    if (clear_kv_cache && g_context != nullptr) {
        llama_memory_clear(llama_get_memory(g_context), false);
    }
}

static void shift_context() {
    if (!g_context) return;
    const int n_discard = (current_position - system_prompt_position) / 2;
    if (n_discard <= 0) return;
    llama_memory_seq_rm(llama_get_memory(g_context), 0, system_prompt_position, system_prompt_position + n_discard);
    llama_memory_seq_add(llama_get_memory(g_context), 0, system_prompt_position + n_discard, current_position, -n_discard);
    current_position -= n_discard;
}

static std::string chat_add_and_format(const std::string &role, const std::string &content) {
    common_chat_msg new_msg;
    new_msg.role = role;
    new_msg.content = content;
    auto formatted = common_chat_format_single(
            g_chat_templates.get(), chat_msgs, new_msg, role == ROLE_USER, /* use_jinja */ true);
    chat_msgs.push_back(new_msg);
    return formatted;
}

static llama_pos stop_generation_position = 0;
static std::string cached_token_chars;
static std::ostringstream assistant_ss;

static void reset_short_term_states() {
    stop_generation_position = 0;
    cached_token_chars.clear();
    assistant_ss.str("");
}

static int decode_tokens_in_batches(
        llama_context *context,
        common_batch &batch,
        const llama_tokens &tokens,
        const llama_pos start_pos,
        const bool compute_last_logit = false) {
    if (!context || tokens.empty()) return 1;
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        if (g_cancel.load()) return 3;
        const int cur_batch_size = std::min((int) tokens.size() - i, BATCH_SIZE);
        batch.clear();
        if (start_pos + i + cur_batch_size >= g_n_ctx - OVERFLOW_HEADROOM) {
            shift_context();
        }
        for (int j = 0; j < cur_batch_size; j++) {
            const llama_token token_id = tokens[i + j];
            const llama_pos position = start_pos + i + j;
            const bool want_logit = compute_last_logit && (i + j == (int) tokens.size() - 1);
            batch.add(token_id, position, 0, want_logit);
        }
        if (llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            LOGe("llama_decode failed during prompt batch decode");
            return 1;
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeProcessSystemPrompt(JNIEnv *env, jobject, jstring jsystem_prompt) {
    if (!g_context || !g_model || !g_chat_templates) return 1;
    try {
        reset_long_term_states();
        reset_short_term_states();
        const auto *system_prompt = env->GetStringUTFChars(jsystem_prompt, nullptr);
        std::string sp(system_prompt);
        env->ReleaseStringUTFChars(jsystem_prompt, system_prompt);

        const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
        std::string formatted_system_prompt = has_chat_template ? chat_add_and_format(ROLE_SYSTEM, sp) : sp;
        auto system_tokens = common_tokenize(g_context, formatted_system_prompt, has_chat_template, has_chat_template);
        const int max_batch_size = std::max(32, g_n_ctx - OVERFLOW_HEADROOM);
        if ((int) system_tokens.size() > max_batch_size) {
            // Keep the tail of very long system prompts rather than failing hard.
            system_tokens.erase(system_tokens.begin(), system_tokens.end() - max_batch_size);
        }
        if (decode_tokens_in_batches(g_context, g_batch, system_tokens, current_position)) return 2;
        system_prompt_position = current_position = (int) system_tokens.size();
        return 0;
    } catch (const std::exception &e) {
        LOGe("processSystemPrompt exception: %s", e.what());
        return 3;
    } catch (...) { return 4; }
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeProcessUserPrompt(JNIEnv *env, jobject, jstring juser_prompt, jint n_predict) {
    if (!g_context || !g_model || !g_sampler || !g_chat_templates) return 1;
    try {
        reset_short_term_states();
        const auto *const user_prompt = env->GetStringUTFChars(juser_prompt, nullptr);
        std::string up(user_prompt);
        env->ReleaseStringUTFChars(juser_prompt, user_prompt);

        const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
        std::string formatted_user_prompt = has_chat_template ? chat_add_and_format(ROLE_USER, up) : up;
        auto user_tokens = common_tokenize(g_context, formatted_user_prompt, has_chat_template, has_chat_template);
        const int max_batch_size = std::max(32, g_n_ctx - OVERFLOW_HEADROOM);
        if ((int) user_tokens.size() > max_batch_size) {
            user_tokens.erase(user_tokens.begin(), user_tokens.end() - max_batch_size);
        }
        if (decode_tokens_in_batches(g_context, g_batch, user_tokens, current_position, true)) return 2;
        current_position += (int) user_tokens.size();
        stop_generation_position = current_position + std::max(1, (int) n_predict);
        return 0;
    } catch (const std::exception &e) {
        LOGe("processUserPrompt exception: %s", e.what());
        return 3;
    } catch (...) { return 4; }
}

static bool is_valid_utf8(const char *string) {
    if (!string) return true;
    const auto *bytes = (const unsigned char *) string;
    while (*bytes != 0x00) {
        int num;
        if ((*bytes & 0x80) == 0x00) num = 1;
        else if ((*bytes & 0xE0) == 0xC0) num = 2;
        else if ((*bytes & 0xF0) == 0xE0) num = 3;
        else if ((*bytes & 0xF8) == 0xF0) num = 4;
        else return false;
        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) return false;
            bytes += 1;
        }
    }
    return true;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeGenerateNextToken(JNIEnv *env, jobject) {
    if (!g_context || !g_model || !g_sampler) return nullptr;
    try {
        if (current_position >= g_n_ctx - OVERFLOW_HEADROOM) shift_context();
        if (current_position >= stop_generation_position) return nullptr;

        const auto new_token_id = common_sampler_sample(g_sampler, g_context, -1);
        common_sampler_accept(g_sampler, new_token_id, true);

        g_batch.clear();
        g_batch.add(new_token_id, current_position, 0, true);
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) return nullptr;
        current_position++;

        if (llama_vocab_is_eog(llama_model_get_vocab(g_model), new_token_id)) {
            chat_add_and_format(ROLE_ASSISTANT, assistant_ss.str());
            return nullptr;
        }

        auto new_token_chars = common_token_to_piece(g_context, new_token_id, true);
        cached_token_chars += new_token_chars;
        if (is_valid_utf8(cached_token_chars.c_str())) {
            jstring result = env->NewStringUTF(cached_token_chars.c_str());
            assistant_ss << cached_token_chars;
            cached_token_chars.clear();
            return result;
        }
        return env->NewStringUTF("");
    } catch (const std::exception &e) {
        LOGe("generateNextToken exception: %s", e.what());
        return nullptr;
    } catch (...) { return nullptr; }
}

/**
 * JEV-style decision head inference: runs a single forward pass on the decision prompt,
 * then scores candidate labels over the next-token logit distribution (temperature=0 argmax
 * and softmax confidence are computed in Kotlin). Optional logit biases mirror decision_head.json.
 */
extern "C"
JNIEXPORT jfloatArray JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeScoreChoices(
        JNIEnv *env, jobject, jstring jsystem_prompt, jstring juser_prompt, jobjectArray jchoices, jfloatArray jbiases) {
    if (!g_context || !g_model || !g_chat_templates || !jchoices) return nullptr;
    try {
        const auto *sys_c = env->GetStringUTFChars(jsystem_prompt, nullptr);
        std::string sys(sys_c ? sys_c : "");
        if (sys_c) env->ReleaseStringUTFChars(jsystem_prompt, sys_c);
        const auto *usr_c = env->GetStringUTFChars(juser_prompt, nullptr);
        std::string usr(usr_c ? usr_c : "");
        if (usr_c) env->ReleaseStringUTFChars(juser_prompt, usr_c);

        reset_long_term_states();
        reset_short_term_states();
        std::vector<common_chat_msg> msgs;
        if (!sys.empty()) {
            common_chat_msg sm; sm.role = ROLE_SYSTEM; sm.content = sys;
            chat_msgs.push_back(sm);
        }
        common_chat_msg um; um.role = ROLE_USER; um.content = usr;
        std::string formatted = common_chat_format_single(g_chat_templates.get(), chat_msgs, um, true, true);
        chat_msgs.push_back(um);

        auto tokens = common_tokenize(g_context, formatted, true, true);
        const int max_prompt = std::max(32, g_n_ctx - 32);
        if ((int) tokens.size() > max_prompt) {
            tokens.erase(tokens.begin(), tokens.end() - max_prompt);
        }
        if (tokens.empty() || decode_tokens_in_batches(g_context, g_batch, tokens, 0, true) != 0) return nullptr;

        const float *logits = llama_get_logits(g_context);
        if (!logits) return nullptr;
        const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(g_model));
        std::vector<float> snap(logits, logits + n_vocab);

        const jsize n_choices = env->GetArrayLength(jchoices);
        std::vector<float> out((size_t) n_choices, -1e9f);
        for (jsize c = 0; c < n_choices; ++c) {
            auto jc = (jstring) env->GetObjectArrayElement(jchoices, c);
            const char *cc = jc ? env->GetStringUTFChars(jc, nullptr) : nullptr;
            std::string label = cc ? cc : "";
            if (jc && cc) env->ReleaseStringUTFChars(jc, cc);
            auto ct = common_tokenize(g_context, " " + label, false, false);
            if (ct.empty()) ct = common_tokenize(g_context, label, false, false);
            if (!ct.empty()) {
                out[c] = (ct[0] >= 0 && ct[0] < n_vocab) ? snap[ct[0]] : -1e9f;
            }
        }

        if (jbiases) {
            const jsize bn = env->GetArrayLength(jbiases);
            if (bn >= n_choices) {
                std::vector<jfloat> b((size_t) n_choices);
                env->GetFloatArrayRegion(jbiases, 0, n_choices, b.data());
                for (jsize c = 0; c < n_choices; ++c) out[c] += b[c];
            }
        }

        // Restore clean KV for subsequent chat usage
        reset_long_term_states();
        jfloatArray arr = env->NewFloatArray(n_choices);
        if (arr) env->SetFloatArrayRegion(arr, 0, n_choices, out.data());
        return arr;
    } catch (const std::exception &e) {
        LOGe("nativeScoreChoices exception: %s", e.what());
        reset_long_term_states();
        return nullptr;
    } catch (...) {
        reset_long_term_states();
        return nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeUnload(JNIEnv *, jobject) {
    try {
        reset_long_term_states(false);
        reset_short_term_states();
        free_model();
    } catch (...) { free_model(); }
    current_position = 0;
    system_prompt_position = 0;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeResetConversation(JNIEnv *, jobject) {
    reset_long_term_states();
    reset_short_term_states();
}

extern "C"
JNIEXPORT void JNICALL
Java_com_aether_controlcenter_ai_LlamaNativeBridge_nativeShutdown(JNIEnv *, jobject) {
    try { free_model(); } catch (...) {}
    llama_backend_free();
}
