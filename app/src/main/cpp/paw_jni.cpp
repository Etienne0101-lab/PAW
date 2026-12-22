// PAW native inference bridge: llama.cpp (pinned, CPU-only) behind a small JNI surface.
// One model + one context at a time by design: on an 8 GB phone, sequential
// scheduling beats co-resident models. All entry points are mutex-guarded.
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#if defined(__aarch64__)
#include <sys/auxv.h>
#endif
#include "llama.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "PAW", __VA_ARGS__)

namespace {
std::mutex g_mu;
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
llama_context_params g_ctx_params{};
std::string g_model_path;
std::atomic<bool> g_cancel{false};
std::atomic<bool> g_loaded{false};  // lock-free: UI polls this during generation
bool g_backend_ready = false;

std::string jstr(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}
jstring to_jstr(JNIEnv* env, const std::string& s) { return env->NewStringUTF(s.c_str()); }

std::string json_escape(const std::string& s) {
    std::string o;
    for (char c : s) {
        switch (c) {
            case '"': o += "\\\""; break;
            case '\\': o += "\\\\"; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); o += b; }
                else o += c;
        }
    }
    return o;
}

void free_ctx_locked() { if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; } }
void free_all_locked() {
    g_loaded.store(false);
    free_ctx_locked();
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_model_path.clear();
}
bool make_ctx_locked() {
    free_ctx_locked();
    g_ctx = llama_init_from_model(g_model, g_ctx_params);
    return g_ctx != nullptr;
}
}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeInit(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    return to_jstr(env, "llama.cpp b5740 (CPU-only, ggml runtime dispatch)");
}

JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeCpuFeatures(JNIEnv* env, jobject) {
    std::vector<std::string> f;
#if defined(__aarch64__)
    const unsigned long hw = getauxval(AT_HWCAP);
    const unsigned long hw2 = getauxval(AT_HWCAP2);
    auto has = [&](int bit) { return (hw >> bit) & 1UL; };
    auto has2 = [&](int bit) { return (hw2 >> bit) & 1UL; };
    if (has(0)) f.emplace_back("fp");
    if (has(1)) f.emplace_back("asimd/neon");
    if (has(3)) f.emplace_back("aes");
    if (has(5)) f.emplace_back("sha2");
    if (has(7)) f.emplace_back("crc32");
    if (has(8)) f.emplace_back("atomics");
    if (has(10)) f.emplace_back("asimdhp/fp16");
    if (has(20)) f.emplace_back("asimddp/dotprod");
    if (has(22)) f.emplace_back("sve");
    // HWCAP2 bits (aarch64): sve2=1, svei8mm=9, svebf16=12, i8mm=13, bf16=14
    if (has2(1)) f.emplace_back("sve2");
    if (has2(9)) f.emplace_back("svei8mm");
    if (has2(12)) f.emplace_back("svebf16");
    if (has2(13)) f.emplace_back("i8mm");
    if (has2(14)) f.emplace_back("bf16");
#else
    f.emplace_back("non-aarch64");
#endif
    std::string out;
    for (size_t i = 0; i < f.size(); ++i) { if (i) out += ", "; out += f[i]; }
    return to_jstr(env, out.empty() ? "unknown" : out);
}

// Returns JSON: ok, error, desc, nParams, sizeBytes, nCtxTrain, nVocab, hasChatTemplate, arch
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeInspect(JNIEnv* env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    const std::string path = jstr(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.vocab_only = true;
    mp.use_mmap = true;
    llama_model* m = llama_model_load_from_file(path.c_str(), mp);
    if (!m) return to_jstr(env, "{\"ok\":false,\"error\":\"llama.cpp could not parse this GGUF (unsupported architecture or corrupt file)\"}");
    char desc[256] = {0};
    llama_model_desc(m, desc, sizeof desc);
    char arch[128] = {0};
    llama_model_meta_val_str(m, "general.architecture", arch, sizeof arch);
    const llama_vocab* vocab = llama_model_get_vocab(m);
    const bool tmpl = llama_model_chat_template(m, nullptr) != nullptr;
    char buf[1024];
    snprintf(buf, sizeof buf,
             "{\"ok\":true,\"desc\":\"%s\",\"arch\":\"%s\",\"nParams\":%llu,\"sizeBytes\":%llu,"
             "\"nCtxTrain\":%d,\"nVocab\":%d,\"hasChatTemplate\":%s}",
             json_escape(desc).c_str(), json_escape(arch).c_str(),
             (unsigned long long)llama_model_n_params(m),
             (unsigned long long)llama_model_size(m),
             llama_model_n_ctx_train(m),
             vocab ? llama_vocab_n_tokens(vocab) : 0,
             tmpl ? "true" : "false");
    llama_model_free(m);
    return to_jstr(env, buf);
}

// Returns "" on success, error message otherwise.
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeLoad(JNIEnv* env, jobject, jstring jpath,
                                                   jint nCtx, jint nThreads, jint nBatch) {
    g_cancel.store(true);  // release any in-flight generation before locking
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    free_all_locked();
    const std::string path = jstr(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;  // CPU-first, always. GPU is never required.
    mp.use_mmap = true;
    mp.use_mlock = false;
    g_model = llama_model_load_from_file(path.c_str(), mp);
    if (!g_model) return to_jstr(env, "Failed to load model (unsupported GGUF, corrupt file, or out of memory).");
    g_ctx_params = llama_context_default_params();
    g_ctx_params.n_ctx = static_cast<uint32_t>(nCtx);
    g_ctx_params.n_batch = static_cast<uint32_t>(nBatch);
    g_ctx_params.n_ubatch = static_cast<uint32_t>(std::min(nBatch, 128));  // smaller compute buffers, faster TTFT
    g_ctx_params.n_threads = nThreads;
    g_ctx_params.n_threads_batch = nThreads;
    if (!make_ctx_locked()) {
        free_all_locked();
        return to_jstr(env, "Model loaded but context creation failed — reduce context length or threads.");
    }
    g_model_path = path;
    g_loaded.store(true);
    LOGI("loaded %s ctx=%d threads=%d", path.c_str(), nCtx, nThreads);
    return to_jstr(env, "");
}

JNIEXPORT void JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeUnload(JNIEnv*, jobject) {
    g_cancel.store(true);
    std::lock_guard<std::mutex> lock(g_mu);
    free_all_locked();
}

JNIEXPORT void JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeCancel(JNIEnv*, jobject) { g_cancel.store(true); }

JNIEXPORT jboolean JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeIsLoaded(JNIEnv*, jobject) {
    // Never lock here: generate() holds g_mu for the whole reply and the UI
    // polls this on every streaming recomposition. Locking froze the UI (ANR).
    return g_loaded.load() ? JNI_TRUE : JNI_FALSE;
}

// Apply the model's own GGUF chat template. roles/contents are parallel arrays.
// Returns "" when the model ships no template (caller falls back to ChatML).
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeApplyChatTemplate(
        JNIEnv* env, jobject, jobjectArray jroles, jobjectArray jcontents) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_model) return to_jstr(env, "");
    const char* tmpl = llama_model_chat_template(g_model, nullptr);
    if (!tmpl) return to_jstr(env, "");
    const jsize n = env->GetArrayLength(jroles);
    std::vector<std::string> roles(n), contents(n);
    std::vector<llama_chat_message> msgs(n);
    for (jsize i = 0; i < n; ++i) {
        roles[i] = jstr(env, (jstring)env->GetObjectArrayElement(jroles, i));
        contents[i] = jstr(env, (jstring)env->GetObjectArrayElement(jcontents, i));
        msgs[i] = {roles[i].c_str(), contents[i].c_str()};
    }
    std::vector<char> buf(64 * 1024);
    int32_t len = llama_chat_apply_template(tmpl, msgs.data(), n, true, buf.data(), (int32_t)buf.size());
    if (len > (int32_t)buf.size()) {
        buf.resize(len + 1);
        len = llama_chat_apply_template(tmpl, msgs.data(), n, true, buf.data(), (int32_t)buf.size());
    }
    if (len < 0) return to_jstr(env, "");
    return to_jstr(env, std::string(buf.data(), len));
}

// Streaming generation. sink.onToken(String) per piece; returns JSON stats.
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeGenerate(
        JNIEnv* env, jobject, jstring jprompt, jint maxTokens, jfloat temperature,
        jfloat topP, jint topK, jlong seed, jobject sink) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto fail = [&](const std::string& e) {
        return to_jstr(env, "{\"ok\":false,\"error\":\"" + json_escape(e) + "\"}");
    };
    if (!g_model || !g_ctx) return fail("No model loaded.");
    g_cancel.store(false);
    const std::string prompt = jstr(env, jprompt);
    const llama_vocab* vocab = llama_model_get_vocab(g_model);

    // Fresh KV state per request: PAW sends the full conversation each turn,
    // which keeps agent/RAG context assembly explicit and auditable.
    if (!make_ctx_locked()) return fail("Context recreation failed (out of memory?).");

    const int n_prompt_max = (int)prompt.size() + 64;
    std::vector<llama_token> tokens(n_prompt_max);
    int n_prompt = llama_tokenize(vocab, prompt.c_str(), (int32_t)prompt.size(),
                                  tokens.data(), n_prompt_max, true, true);
    if (n_prompt < 0) return fail("Tokenization failed.");
    tokens.resize(n_prompt);
    const int n_ctx = (int)g_ctx_params.n_ctx;
    if (n_prompt >= n_ctx - 8) return fail("Prompt fills the context window — shorten it or raise context length.");

    jclass sink_cls = env->GetObjectClass(sink);
    jmethodID on_token = env->GetMethodID(sink_cls, "onToken", "(Ljava/lang/String;)V");

    auto t0 = std::chrono::steady_clock::now();
    llama_batch batch = llama_batch_init(std::max(1, (int)g_ctx_params.n_batch), 0, 1);
    auto decode_tokens = [&](const std::vector<llama_token>& toks, int pos0) -> bool {
        for (size_t i = 0; i < toks.size();) {
            batch.n_tokens = 0;
            const size_t chunk = std::min<size_t>(toks.size() - i, g_ctx_params.n_batch);
            for (size_t j = 0; j < chunk; ++j) {
                const int k = batch.n_tokens++;
                batch.token[k] = toks[i + j];
                batch.pos[k] = pos0 + (int)(i + j);
                batch.n_seq_id[k] = 1;
                batch.seq_id[k][0] = 0;
                batch.logits[k] = (i + j == toks.size() - 1) ? 1 : 0;
            }
            if (llama_decode(g_ctx, batch) != 0) return false;
            i += chunk;
            if (g_cancel.load()) return false;
        }
        return true;
    };

    if (!decode_tokens(tokens, 0)) {
        llama_batch_free(batch);
        return fail(g_cancel.load() ? "Cancelled." : "Prompt decode failed (out of memory?).");
    }
    auto t_first = std::chrono::steady_clock::now();

    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        if (topK > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist((uint32_t)seed));
    }

    int pos = n_prompt;
    int generated = 0;
    std::string utf8_pending;  // incomplete UTF-8 tail held across tokens
    std::string piece_buf;
    bool cancelled = false;
    while (generated < maxTokens && pos < n_ctx) {
        if (g_cancel.load()) { cancelled = true; break; }
        llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        char piece[256];
        int plen = llama_token_to_piece(vocab, tok, piece, sizeof piece, 0, true);
        if (plen > 0 && on_token) {
            // NewStringUTF aborts on invalid UTF-8 (CheckJNI in debug builds);
            // BPE pieces can split multi-byte chars, so emit only the
            // complete-UTF-8 prefix and hold the tail for the next token.
            utf8_pending.append(piece, plen);
            size_t emit_len = utf8_pending.size();
            for (size_t i = utf8_pending.size(); i-- > 0 && utf8_pending.size() - i <= 4;) {
                unsigned char c = utf8_pending[i];
                if ((c & 0xC0) != 0x80) {
                    size_t need = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
                    if (utf8_pending.size() - i < need) emit_len = i;
                    break;
                }
            }
            if (emit_len > 0) {
                std::string out = utf8_pending.substr(0, emit_len);
                utf8_pending.erase(0, emit_len);
                jstring js = env->NewStringUTF(out.c_str());
                env->CallVoidMethod(sink, on_token, js);
                env->DeleteLocalRef(js);
                if (env->ExceptionCheck()) { env->ExceptionClear(); cancelled = true; break; }
            }
        }
        ++generated;
        std::vector<llama_token> one{tok};
        if (!decode_tokens(one, pos)) { cancelled = g_cancel.load(); break; }
        ++pos;
    }
    auto t_end = std::chrono::steady_clock::now();
    llama_sampler_free(smpl);
    llama_batch_free(batch);

    const double ttft_ms = std::chrono::duration<double, std::milli>(t_first - t0).count();
    const double total_ms = std::chrono::duration<double, std::milli>(t_end - t0).count();
    const double gen_ms = std::chrono::duration<double, std::milli>(t_end - t_first).count();
    const double tps = gen_ms > 0 ? generated * 1000.0 / gen_ms : 0;
    const double pp_tps = ttft_ms > 0 ? n_prompt * 1000.0 / ttft_ms : 0;
    char buf[512];
    snprintf(buf, sizeof buf,
             "{\"ok\":true,\"cancelled\":%s,\"promptTokens\":%d,\"generatedTokens\":%d,"
             "\"ttftMs\":%.1f,\"totalMs\":%.1f,\"tokensPerSec\":%.2f,\"promptTokensPerSec\":%.2f}",
             cancelled ? "true" : "false", n_prompt, generated, ttft_ms, total_ms, tps, pp_tps);
    return to_jstr(env, buf);
}

}  // extern "C"
