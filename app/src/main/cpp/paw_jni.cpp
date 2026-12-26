// PAW native inference bridge: llama.cpp (pinned, CPU-only) behind a small JNI surface.
// One model + one context at a time by design: on an 8 GB phone, sequential
// scheduling beats co-resident models. All entry points are mutex-guarded.
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#if defined(__aarch64__)
#include <sys/auxv.h>
#endif
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "ggml.h"
#include "ggml-opt.h"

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
        jfloat topP, jint topK, jlong seed, jstring jgrammar, jobject sink) {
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
    // Grammar-guided decoding: GBNF sampler masks logits to grammar-valid
    // tokens only (OpenUI Lang / JSON / tool calls). Empty = unconstrained.
    const std::string grammar = jgrammar ? jstr(env, jgrammar) : "";
    if (!grammar.empty()) {
        llama_sampler* grmr = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (!grmr) {
            llama_sampler_free(smpl); llama_batch_free(batch);
            return fail("Grammar failed to parse (GBNF). Generation not started.");
        }
        llama_sampler_chain_add(smpl, grmr);
    }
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


// ===== Vision (v1.12.0): libmtmd + SmolVLM-class projector =====
// Standalone load (text model + mmproj), image bytes in, streamed text out.
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeVision(
        JNIEnv* env, jobject, jstring jModel, jstring jMmproj, jbyteArray jImage,
        jstring jPrompt, jint maxTokens, jint nThreads, jobject sink) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto fail = [&](const std::string& e) {
        return to_jstr(env, "{\"ok\":false,\"error\":\"" + json_escape(e) + "\"}");
    };
    if (g_model) return fail("Unload the inference model first (vision loads its own pair).");
    g_cancel.store(false);
    const std::string model_path = jstr(env, jModel);
    const std::string mmproj_path = jstr(env, jMmproj);
    const std::string prompt = jstr(env, jPrompt);
    auto t0 = std::chrono::steady_clock::now();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model* model = llama_model_load_from_file(model_path.c_str(), mp);
    if (!model) return fail("Vision model failed to load.");
    mtmd_context_params mparams = mtmd_context_params_default();
    mparams.use_gpu = false;
    mparams.n_threads = nThreads;
    mparams.print_timings = false;
    mtmd_context* mctx = mtmd_init_from_file(mmproj_path.c_str(), model, mparams);
    if (!mctx) { llama_model_free(model); return fail("mmproj failed to load (mismatched pair?)."); }
    if (!mtmd_support_vision(mctx)) {
        mtmd_free(mctx); llama_model_free(model);
        return fail("This mmproj does not support vision input.");
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 4096; cp.n_batch = 512; cp.n_ubatch = 128;
    cp.n_threads = nThreads; cp.n_threads_batch = nThreads;
    llama_context* ctx = llama_init_from_model(model, cp);
    auto t_loaded = std::chrono::steady_clock::now();
    if (!ctx) { mtmd_free(mctx); llama_model_free(model); return fail("Vision context failed."); }

    const jsize img_len = env->GetArrayLength(jImage);
    std::vector<unsigned char> img(img_len);
    env->GetByteArrayRegion(jImage, 0, img_len, (jbyte*)img.data());
    mtmd_bitmap* bitmap = mtmd_helper_bitmap_init_from_buf(mctx, img.data(), img.size());
    if (!bitmap) {
        llama_free(ctx); mtmd_free(mctx); llama_model_free(model);
        return fail("Image decode failed (use jpg/png/bmp/gif).");
    }
    // Chat template with media marker in the user turn.
    const std::string marker = mtmd_default_marker();
    std::string full = marker + "\n" + prompt;
    const char* tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl) {
        llama_chat_message msgs[1] = {{"user", full.c_str()}};
        std::vector<char> buf(64 * 1024);
        int32_t len = llama_chat_apply_template(tmpl, msgs, 1, true, buf.data(), (int32_t)buf.size());
        if (len > 0 && len <= (int32_t)buf.size()) full.assign(buf.data(), len);
    }
    mtmd_input_chunks* chunks = mtmd_input_chunks_init();
    mtmd_input_text text{full.c_str(), true, true};
    const mtmd_bitmap* bitmaps[1] = {bitmap};
    int32_t tok_rc = mtmd_tokenize(mctx, chunks, &text, bitmaps, 1);
    if (tok_rc != 0) {
        mtmd_input_chunks_free(chunks); mtmd_bitmap_free(bitmap);
        llama_free(ctx); mtmd_free(mctx); llama_model_free(model);
        return fail("Vision tokenize failed rc=" + std::to_string(tok_rc));
    }
    llama_pos n_past = 0;
    int32_t eval_rc = mtmd_helper_eval_chunks(mctx, ctx, chunks, 0, 0, 512, true, &n_past);
    mtmd_input_chunks_free(chunks);
    mtmd_bitmap_free(bitmap);
    if (eval_rc != 0) {
        llama_free(ctx); mtmd_free(mctx); llama_model_free(model);
        return fail("Vision encode/decode failed rc=" + std::to_string(eval_rc));
    }
    auto t_first = std::chrono::steady_clock::now();
    const llama_vocab* vocab = llama_model_get_vocab(model);
    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(42));
    jclass sink_cls = env->GetObjectClass(sink);
    jmethodID on_token = sink_cls ? env->GetMethodID(sink_cls, "onToken", "(Ljava/lang/String;)V") : nullptr;
    llama_batch batch = llama_batch_init(1, 0, 1);
    int generated = 0;
    std::string pending;
    while (generated < maxTokens && n_past < 4096) {
        if (g_cancel.load()) break;
        llama_token tok = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        char piece[256];
        int plen = llama_token_to_piece(vocab, tok, piece, sizeof piece, 0, true);
        if (plen > 0 && on_token) {
            pending.append(piece, plen);
            size_t emit = pending.size();
            for (size_t i = pending.size(); i-- > 0 && pending.size() - i <= 4;) {
                unsigned char c = pending[i];
                if ((c & 0xC0) != 0x80) {
                    size_t need = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
                    if (pending.size() - i < need) emit = i;
                    break;
                }
            }
            if (emit > 0) {
                jstring js = env->NewStringUTF(pending.substr(0, emit).c_str());
                env->CallVoidMethod(sink, on_token, js);
                env->DeleteLocalRef(js);
                pending.erase(0, emit);
                if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
            }
        }
        ++generated;
        batch.n_tokens = 1;
        batch.token[0] = tok; batch.pos[0] = n_past;
        batch.n_seq_id[0] = 1; batch.seq_id[0][0] = 0; batch.logits[0] = 1;
        if (llama_decode(ctx, batch) != 0) break;
        ++n_past;
    }
    auto t_end = std::chrono::steady_clock::now();
    llama_batch_free(batch);
    llama_sampler_free(smpl);
    llama_free(ctx); mtmd_free(mctx); llama_model_free(model);
    const double load_ms = std::chrono::duration<double, std::milli>(t_loaded - t0).count();
    const double ttft = std::chrono::duration<double, std::milli>(t_first - t_loaded).count();
    const double gen_ms = std::chrono::duration<double, std::milli>(t_end - t_first).count();
    char buf[256];
    snprintf(buf, sizeof buf,
        "{\"ok\":true,\"generatedTokens\":%d,\"ttftMs\":%.1f,\"loadMs\":%.1f,\"tokensPerSec\":%.2f}",
        generated, ttft, load_ms, gen_ms > 0 ? generated * 1000.0 / gen_ms : 0);
    return to_jstr(env, buf);
}

// ===== On-device fine-tuning (v1.5.0) =====
// Real gradient training via llama.cpp's training API (llama_opt_init /
// llama_opt_epoch, ggml AdamW, cross-entropy). Only F32 tensors are
// trainable upstream: norm tensors are F32 even in quantized models, so
// scope 0 works on any GGUF; wider scopes need an F32 base model.
namespace {
struct TrainFilter { int scope; int n_layer; int tensors = 0; int64_t params = 0; };
std::atomic<int> g_train_done{0};
std::atomic<int> g_train_total{0};
std::atomic<bool> g_train_cancel{false};

bool train_param_filter(const ggml_tensor* t, void* ud) {
    auto* f = static_cast<TrainFilter*>(ud);
    const std::string name = t->name;
    bool take = false;
    const bool is_norm = name.find("_norm") != std::string::npos;
    if (f->scope == 0) {
        take = is_norm;
    } else if (f->scope >= 4) {
        take = true;
    } else {
        const int k = f->scope == 1 ? 2 : f->scope == 2 ? 4 : 8;
        if (is_norm || name == "output.weight" || name == "output.bias") take = true;
        else if (name.rfind("blk.", 0) == 0) {
            const int layer = atoi(name.c_str() + 4);
            take = layer >= f->n_layer - k;
        }
    }
    if (take) { f->tensors++; f->params += ggml_nelements(t); }
    return take;
}
void train_progress(bool train, ggml_opt_context_t, ggml_opt_dataset_t,
                    ggml_opt_result_t, int64_t idata, int64_t ndata, int64_t) {
    if (train) { g_train_done.store((int)idata); g_train_total.store((int)ndata); }
}
}  // namespace

JNIEXPORT void JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeTrainCancel(JNIEnv*, jobject) {
    g_train_cancel.store(true);
}
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeTrainProgress(JNIEnv* env, jobject) {
    char buf[128];
    snprintf(buf, sizeof buf, "{\"done\":%d,\"total\":%d}",
             g_train_done.load(), g_train_total.load());
    return to_jstr(env, buf);
}

// Trains a separate model instance (inference model must be unloaded first
// by the caller to bound RAM) and saves the fine-tuned GGUF to outPath.
// scope: 0 norms, 1 last2, 2 last4, 3 last8, 4 all. Returns JSON report.
JNIEXPORT jstring JNICALL
Java_com_ecogreen_paw_core_NativeBridge_nativeTrain(
        JNIEnv* env, jobject, jstring jmodel, jstring jtext, jstring jout,
        jint nCtx, jint epochs, jfloat lr, jint scope, jint nThreads, jint maskMode) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto fail = [&](const std::string& e) {
        return to_jstr(env, "{\"ok\":false,\"error\":\"" + json_escape(e) + "\"}");
    };
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    if (g_model) return fail("Unload the inference model first (training needs the RAM).");
    const std::string model_path = jstr(env, jmodel);
    const std::string text = jstr(env, jtext);
    const std::string out_path = jstr(env, jout);
    g_train_cancel.store(false);
    g_train_done.store(0); g_train_total.store(0);
    const auto t0 = std::chrono::steady_clock::now();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = false;  // training writes weights; mmap would be read-only
    mp.use_mlock = false;
    llama_model* model = llama_model_load_from_file(model_path.c_str(), mp);
    if (!model) return fail("Could not load base model for training (OOM or bad GGUF).");

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t)nCtx;
    cp.n_batch = (uint32_t)nCtx;
    cp.n_ubatch = (uint32_t)std::min(nCtx, 64);
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    cp.type_k = GGML_TYPE_F32;  // OUT_PROD backward needs F32 KV
    cp.type_v = GGML_TYPE_F32;
    llama_context* ctx = llama_init_from_model(model, cp);
    auto t_loaded = std::chrono::steady_clock::now();
    if (!ctx) { llama_model_free(model); return fail("Training context creation failed (RAM)."); }

    const llama_vocab* vocab = llama_model_get_vocab(model);
    std::vector<llama_token> tokens(text.size() + 16);
    int32_t n_tok = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(),
                                   tokens.data(), (int32_t)tokens.size(), true, true);
    if (n_tok < 0) {
        tokens.resize(-n_tok);
        n_tok = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(),
                               tokens.data(), (int32_t)tokens.size(), true, true);
    }
    if (n_tok <= nCtx + 1) {
        llama_free(ctx); llama_model_free(model);
        return fail("Training text too short: need more than ctx+1 tokens.");
    }
    tokens.resize(n_tok);

    const int64_t ne = nCtx;
    const int64_t stride = std::max<int64_t>(1, ne / 2);
    const int64_t ndata = (n_tok - ne - 1) / stride;
    if (ndata < 2) {
        llama_free(ctx); llama_model_free(model);
        return fail("Not enough datapoints; add text or reduce ctx.");
    }
    // Gradient-density gating (v1.10 experiment): score each datapoint's
    // mean CE under the base model, keep the learnable band [p20, p90] —
    // drop already-known (low loss) and noise/irreducible (high loss).
    std::vector<int64_t> keep;
    double gate_mean_loss = 0;
    if (maskMode == 1 && ndata >= 10) {
        std::vector<double> losses(ndata, 0);
        const int n_vocab = llama_vocab_n_tokens(vocab);
        for (int64_t i = 0; i < ndata; ++i) {
            if (g_train_cancel.load()) break;
            llama_context* sctx = llama_init_from_model(model, cp);
            if (!sctx) break;
            llama_batch b = llama_batch_init((int)ne, 0, 1);
            for (int64_t j = 0; j < ne; ++j) {
                b.token[j] = tokens[i * stride + j];
                b.pos[j] = (int32_t)j;
                b.n_seq_id[j] = 1; b.seq_id[j][0] = 0; b.logits[j] = 1;
            }
            b.n_tokens = (int32_t)ne;
            double sum = 0; int cnt = 0;
            if (llama_decode(sctx, b) == 0) {
                for (int64_t j = 0; j < ne; ++j) {
                    const float* logits = llama_get_logits_ith(sctx, (int32_t)j);
                    if (!logits) continue;
                    const llama_token label = tokens[i * stride + j + 1];
                    float mx = logits[0];
                    for (int v = 1; v < n_vocab; ++v) mx = std::max(mx, logits[v]);
                    double denom = 0;
                    for (int v = 0; v < n_vocab; ++v) denom += exp((double)logits[v] - mx);
                    sum += (mx + log(denom)) - logits[label];
                    cnt++;
                }
            }
            losses[i] = cnt ? sum / cnt : 0;
            llama_batch_free(b);
            llama_free(sctx);
        }
        std::vector<double> sorted = losses;
        std::sort(sorted.begin(), sorted.end());
        const double lo = sorted[(size_t)(ndata * 0.20)];
        const double hi = sorted[(size_t)std::min<int64_t>(ndata - 1, (int64_t)(ndata * 0.90))];
        for (int64_t i = 0; i < ndata; ++i) {
            gate_mean_loss += losses[i];
            if (losses[i] >= lo && losses[i] <= hi) keep.push_back(i);
        }
        gate_mean_loss /= (double)ndata;
        LOGI("gradient-density gate: kept %zu/%lld datapoints, mean loss %.3f band [%.3f, %.3f]",
             keep.size(), (long long)ndata, gate_mean_loss, lo, hi);
    }
    const int64_t nkeep = keep.empty() ? ndata : (int64_t)keep.size();
    ggml_opt_dataset_t dataset = ggml_opt_dataset_init(
        GGML_TYPE_I32, GGML_TYPE_I32, ne, ne, nkeep, 1);
    llama_token* data = (llama_token*)ggml_opt_dataset_data(dataset)->data;
    llama_token* labels = (llama_token*)ggml_opt_dataset_labels(dataset)->data;
    for (int64_t k = 0; k < nkeep; ++k) {
        const int64_t i = keep.empty() ? k : keep[k];
        memcpy(data + k * ne, tokens.data() + i * stride, ne * sizeof(llama_token));
        memcpy(labels + k * ne, tokens.data() + i * stride + 1, ne * sizeof(llama_token));
    }

    TrainFilter filter{scope, llama_model_n_layer(model), 0, 0};
    // Cosine LR decay with warmup epoch, via optimizer-params callback
    // (Adam state persists across epochs; only alpha changes).
    struct LrSchedule { float lr0; int total_epochs; int epoch; };
    LrSchedule sched{lr, epochs, 0};
    auto get_pars = [](void* ud) {
        auto* sc = (LrSchedule*)ud;
        ggml_opt_optimizer_params pars = ggml_opt_get_default_optimizer_params(nullptr);
        const double t = sc->total_epochs > 1
            ? (double)sc->epoch / (sc->total_epochs - 1) : 0.0;
        const double cosine = 0.5 * (1.0 + cos(3.141592653589793 * t));
        pars.adamw.alpha = (float)(sc->lr0 * (0.1 + 0.9 * cosine));
        return pars;
    };
    llama_opt_params lopt{};
    lopt.n_ctx_train = (uint32_t)nCtx;
    lopt.param_filter = train_param_filter;
    lopt.param_filter_ud = &filter;
    lopt.get_opt_pars = get_pars;
    lopt.get_opt_pars_ud = &sched;
    llama_opt_init(ctx, model, lopt);
    if (filter.tensors == 0) {
        ggml_opt_dataset_free(dataset); llama_free(ctx); llama_model_free(model);
        return fail("No trainable F32 tensors in scope. Wider scopes need an F32 base model.");
    }

    const int64_t idata_split = std::max<int64_t>(1, (int64_t)(nkeep * 0.95));
    ggml_opt_result_t res_train = ggml_opt_result_init();
    ggml_opt_result_t res_eval = ggml_opt_result_init();
    std::string epoch_json;
    int epochs_done = 0;
    for (int epoch = 0; epoch < epochs; ++epoch) {
        if (g_train_cancel.load()) break;
        sched.epoch = epoch;
        llama_opt_epoch(ctx, dataset, res_train, res_eval, idata_split,
                        train_progress, nullptr);
        double loss = 0, acc = 0;
        ggml_opt_result_loss(res_train, &loss, nullptr);
        ggml_opt_result_accuracy(res_train, &acc, nullptr);
        double vloss = 0;
        ggml_opt_result_loss(res_eval, &vloss, nullptr);
        char buf[256];
        snprintf(buf, sizeof buf,
                 "%s{\"epoch\":%d,\"loss\":%.4f,\"acc\":%.4f,\"valLoss\":%.4f,\"ppl\":%.2f}",
                 epoch ? "," : "", epoch + 1, loss, acc, vloss, exp(vloss));
        // Checkpoint each epoch: resume/inspect intermediate weights.
        {
            std::string ckpt = out_path + ".ckpt" + std::to_string(epoch + 1) + ".gguf";
            llama_model_save_to_file(model, ckpt.c_str());
        }
        epoch_json += buf;
        ggml_opt_result_reset(res_train);
        ggml_opt_result_reset(res_eval);
        epochs_done++;
        LOGI("train epoch %d loss=%.4f acc=%.4f", epoch + 1, loss, acc);
    }
    ggml_opt_result_free(res_train);
    ggml_opt_result_free(res_eval);
    ggml_opt_dataset_free(dataset);

    bool saved = false;
    if (epochs_done > 0) {
        llama_model_save_to_file(model, out_path.c_str());  // void in b5740
        FILE* f = fopen(out_path.c_str(), "rb");
        if (f) { fseek(f, 0, SEEK_END); saved = ftell(f) > 1024 * 1024; fclose(f); }
    }
    llama_free(ctx);
    llama_model_free(model);
    const double secs = std::chrono::duration<double>(
        std::chrono::steady_clock::now() - t0).count();
    char buf[1024];
    snprintf(buf, sizeof buf,
             "{\"ok\":%s,\"saved\":%s,\"cancelled\":%s,\"tokens\":%d,\"datapoints\":%lld,"
             "\"trainableTensors\":%d,\"trainableParams\":%lld,\"epochsDone\":%d,"
             "\"keptDatapoints\":%lld,\"gateMeanLoss\":%.4f,"
             "\"seconds\":%.1f,\"epochs\":[%s]}",
             saved ? "true" : "false", saved ? "true" : "false",
             g_train_cancel.load() ? "true" : "false", n_tok, (long long)ndata,
             filter.tensors, (long long)filter.params, epochs_done, (long long)nkeep, gate_mean_loss, secs,
             epoch_json.c_str());
    return to_jstr(env, buf);
}

}  // extern "C"
