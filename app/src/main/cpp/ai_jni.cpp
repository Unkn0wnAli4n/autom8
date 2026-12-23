#include <jni.h>
#include <llama.h>
#include "mtmd.h"
#include "mtmd-helper.h"
#include <ggml-backend.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <vector>

// Local chat over llama.cpp. ggml backends are loadable modules: the CPU backend variant matching the
// processor is chosen at load, and a GPU backend (OpenCL/Adreno) is used when present and requested.
namespace {
constexpr const char* TAG = "Autom8AI";
std::mutex guard;
std::once_flag backends_loaded;
llama_model* model = nullptr;
llama_context* context = nullptr;
std::string loaded_path;
// Tokens currently held in the context's memory (prompt + reply of the last request), so the next request only
// processes what changed after their common start (the long instructions stay put).
std::vector<llama_token> cached;
int loaded_accel = -1;
int loaded_threads = 0;
std::string backend_label;
// The vision projector for the loaded model (Gemma's mmproj), loaded on the first request with a picture.
mtmd_context* vision = nullptr;
std::string vision_path;
std::atomic<long long> active{0};
std::atomic<bool> stop{false};
std::chrono::steady_clock::time_point deadline;
struct Stats { int prompt_tokens = 0; double prompt_ms = 0; int gen_tokens = 0; double gen_ms = 0; } stats;

void fail(JNIEnv* e, const std::string& s) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), s.c_str()); }
std::string string_value(JNIEnv* e, jstring s) { const char* p = e->GetStringUTFChars(s, nullptr); if (!p) return {}; std::string v(p); e->ReleaseStringUTFChars(s, p); return v; }
bool aborted(void*) { return stop.load() || std::chrono::steady_clock::now() >= deadline; }
jstring utf(JNIEnv* e, const std::string& s) { return e->NewStringUTF(s.c_str()); }

void load_backends(const std::string& dir) {
    std::call_once(backends_loaded, [&] {
        ggml_backend_load_all_from_path(dir.c_str());
        llama_backend_init();
        for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
            auto* d = ggml_backend_dev_get(i);
            __android_log_print(ANDROID_LOG_INFO, TAG, "device %zu: %s (%s)", i, ggml_backend_dev_name(d), ggml_backend_dev_description(d));
        }
    });
}
bool is_gpu(ggml_backend_dev_t d) { auto t = ggml_backend_dev_type(d); return t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU; }

/** Enabled CPU features of the loaded CPU variant, e.g. "DOTPROD MATMUL_INT8 SVE2 SME". */
std::string cpu_features() {
    auto* cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!cpu) return {};
    auto* reg = ggml_backend_dev_backend_reg(cpu);
    auto get = reinterpret_cast<ggml_backend_get_features_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_get_features"));
    if (!get) return {};
    std::string out;
    for (auto* f = get(reg); f && f->name; f++) {
        std::string n = f->name, v = f->value ? f->value : "";
        if (v == "1" && n != "ACCELERATE" && n != "OPENMP" && n != "LLAMAFILE" && n != "KLEIDIAI") { if (!out.empty()) out += " "; out += n; }
    }
    return out;
}

void unload_vision() { if (vision) { mtmd_free(vision); vision = nullptr; } vision_path.clear(); }
void unload() {
    unload_vision();
    if (context) { llama_free(context); context = nullptr; }
    if (model) { llama_model_free(model); model = nullptr; }
    loaded_path.clear(); loaded_accel = -1; backend_label.clear(); cached.clear();
}

/** accel: 0 = automatic (GPU if available, else CPU), 1 = GPU required, 2 = CPU only. */
bool load(const std::string& path, int accel, int threads, std::string& error) {
    unload();
    std::vector<ggml_backend_dev_t> gpus;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) if (is_gpu(ggml_backend_dev_get(i))) gpus.push_back(ggml_backend_dev_get(i));
    auto attempt = [&](bool gpu) -> bool {
        std::vector<ggml_backend_dev_t> devices;
        if (gpu) devices.push_back(gpus.front());
        devices.push_back(nullptr);
        auto p = llama_model_default_params();
        p.devices = devices.data();
        p.n_gpu_layers = gpu ? 999 : 0;
        model = llama_model_load_from_file(path.c_str(), p);
        if (!model) return false;
        auto c = llama_context_default_params();
        c.n_ctx = 8192; c.n_batch = 512; c.n_ubatch = 512;
        c.n_threads = threads; c.n_threads_batch = threads;
        c.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        c.op_offload = gpu;
        context = llama_init_from_model(model, c);
        if (!context) { llama_model_free(model); model = nullptr; return false; }
        std::string features = cpu_features();
        backend_label = gpu ? std::string("GPU · ") + ggml_backend_dev_description(gpus.front())
                            : "CPU · " + std::to_string(threads) + " threads" + (features.empty() ? "" : " · " + features);
        return true;
    };
    bool ok = false;
    if (accel != 2 && !gpus.empty()) ok = attempt(true);
    if (!ok && accel == 1) { error = gpus.empty() ? "No GPU backend is available on this device or build" : "The GPU could not load the model"; return false; }
    if (!ok) ok = attempt(false);
    if (!ok) { error = "Cannot load verified local chat model"; return false; }
    loaded_path = path; loaded_accel = accel; loaded_threads = threads;
    __android_log_print(ANDROID_LOG_INFO, TAG, "loaded model on %s", backend_label.c_str());
    return true;
}
double ms_since(std::chrono::steady_clock::time_point t) { return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count(); }
}

namespace {
/** Samples the reply after the prompt is in memory. track: add the reply's tokens to `cached` (false after a picture,
 *  whose positions `cached` can't describe). Called with the lock held. */
jbyteArray reply(JNIEnv* e, int count, float temperature, jbyteArray grammar, bool track) {
    auto finish = [&] { active.store(0); };
    const auto* vocab = llama_model_get_vocab(model);
    auto sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    // A grammar (GBNF) limits every token to ones that keep the reply inside its shape, so small models can't drift into invalid output.
    if (grammar) {
        const jsize g = e->GetArrayLength(grammar);
        std::string rules(static_cast<size_t>(g), '\0'); e->GetByteArrayRegion(grammar, 0, g, reinterpret_cast<jbyte*>(rules.data()));
        auto* constrained = llama_sampler_init_grammar(vocab, rules.c_str(), "root");
        if (!constrained) { llama_sampler_free(sampler); finish(); fail(e, "Local model: the answer's shape (grammar) is invalid"); return nullptr; }
        llama_sampler_chain_add(sampler, constrained);
    }
    if (temperature <= 0) llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    else { llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40)); llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.9, 1)); llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature)); llama_sampler_chain_add(sampler, llama_sampler_init_dist(42)); }
    std::string answer;
    auto t1 = std::chrono::steady_clock::now();
    for (int i = 0; i < count; i++) {
        if (aborted(nullptr)) { llama_sampler_free(sampler); finish(); fail(e, "Local inference cancelled or timed out"); return nullptr; }
        llama_token token = llama_sampler_sample(sampler, context, -1); if (llama_vocab_is_eog(vocab, token)) break;
        char buffer[1024]; int length = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
        if (length < 0) { llama_sampler_free(sampler); finish(); fail(e, "Local token conversion failed"); return nullptr; }
        answer.append(buffer, static_cast<size_t>(length));
        stats.gen_tokens++;
        if (llama_decode(context, llama_batch_get_one(&token, 1)) != 0) { cached.clear(); llama_sampler_free(sampler); finish(); fail(e, "Local inference failed during decoding"); return nullptr; }
        if (track) cached.push_back(token);
    }
    stats.gen_ms = ms_since(t1);
    llama_sampler_free(sampler); finish();
    jbyteArray result = e->NewByteArray(answer.size()); if (result) e->SetByteArrayRegion(result, 0, answer.size(), reinterpret_cast<const jbyte*>(answer.data())); return result;
}
}

extern "C" JNIEXPORT void JNICALL Java_dev_autom8_ai_LocalChat_nativeCancel(JNIEnv*, jobject, jlong id) { if (active.load() == id) stop.store(true); }

extern "C" JNIEXPORT jstring JNICALL Java_dev_autom8_ai_LocalChat_nativeDevices(JNIEnv* e, jobject, jstring dir) {
    load_backends(string_value(e, dir));
    std::string out;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        auto* d = ggml_backend_dev_get(i);
        auto t = ggml_backend_dev_type(d);
        out += std::string(ggml_backend_dev_name(d)) + "\t" + ggml_backend_dev_description(d) + "\t" +
               (t == GGML_BACKEND_DEVICE_TYPE_CPU ? "cpu" : is_gpu(d) ? "gpu" : t == GGML_BACKEND_DEVICE_TYPE_ACCEL ? "accel" : "other") + "\n";
    }
    std::string f = cpu_features();
    if (!f.empty()) out += "features\t" + f + "\tinfo\n";
    return utf(e, out);
}

extern "C" JNIEXPORT jstring JNICALL Java_dev_autom8_ai_LocalChat_nativeStats(JNIEnv* e, jobject) {
    std::lock_guard<std::mutex> lock(guard);
    return utf(e, backend_label + "\t" + std::to_string(stats.prompt_tokens) + "\t" + std::to_string(stats.prompt_ms) + "\t" + std::to_string(stats.gen_tokens) + "\t" + std::to_string(stats.gen_ms));
}

extern "C" JNIEXPORT void JNICALL Java_dev_autom8_ai_LocalChat_nativeReset(JNIEnv*, jobject) { std::lock_guard<std::mutex> lock(guard); unload(); }

/**
 * The model's own chat template, and the conversation formatted with it by llama.cpp's built-in template
 * formatter, separated by '\x1e' (empty after the separator when llama.cpp doesn't know the template).
 * Loads the model like nativeChat, so the following chat call reuses it.
 */
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_autom8_ai_LocalChat_nativeTemplate(JNIEnv* e, jobject, jstring path, jobjectArray roles, jobjectArray contents, jint accel, jint threads, jstring dir) {
    std::lock_guard<std::mutex> lock(guard);
    load_backends(string_value(e, dir));
    const std::string filename = string_value(e, path);
    if (!model || filename != loaded_path || accel != loaded_accel || threads != loaded_threads) {
        std::string error;
        if (!load(filename, accel, threads, error)) { fail(e, error); return nullptr; }
    }
    const char* tmpl = llama_model_chat_template(model, nullptr);
    std::string templ = tmpl ? tmpl : "";
    const jsize n = e->GetArrayLength(roles);
    std::vector<std::string> r(n), c(n);
    for (jsize i = 0; i < n; i++) {
        auto bytes = [&](jobjectArray a, std::string& to) {
            auto b = (jbyteArray) e->GetObjectArrayElement(a, i); jsize len = e->GetArrayLength(b);
            to.assign(static_cast<size_t>(len), '\0'); e->GetByteArrayRegion(b, 0, len, reinterpret_cast<jbyte*>(to.data())); e->DeleteLocalRef(b);
        };
        bytes(roles, r[i]); bytes(contents, c[i]);
    }
    std::vector<llama_chat_message> msgs(n);
    for (jsize i = 0; i < n; i++) msgs[i] = { r[i].c_str(), c[i].c_str() };
    std::string formatted;
    if (tmpl) {
        int32_t need = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, nullptr, 0);
        if (need > 0) {
            std::vector<char> buf(need + 1);
            int32_t got = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), buf.size());
            if (got > 0) formatted.assign(buf.data(), std::min<int32_t>(got, buf.size()));
        }
    }
    std::string out = templ + "\x1e" + formatted;
    jbyteArray result = e->NewByteArray(out.size()); if (result) e->SetByteArrayRegion(result, 0, out.size(), reinterpret_cast<const jbyte*>(out.data())); return result;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_autom8_ai_LocalChat_nativeChat(JNIEnv* e, jobject, jstring path, jbyteArray input, jint count, jfloat temperature, jlong timeout, jlong request, jint accel, jint threads, jstring dir, jbyteArray grammar) {
    std::lock_guard<std::mutex> lock(guard);
    load_backends(string_value(e, dir));
    active.store(request); stop.store(false); deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout);
    auto finish = [&] { active.store(0); };
    const std::string filename = string_value(e, path);
    if (!model || filename != loaded_path || accel != loaded_accel || threads != loaded_threads) {
        std::string error;
        if (!load(filename, accel, threads, error)) { finish(); fail(e, error); return nullptr; }
    }
    llama_set_abort_callback(context, aborted, nullptr);
    auto* memory = llama_get_memory(context);
    const jsize size = e->GetArrayLength(input);
    if (size < 1 || size > 65536) { finish(); fail(e, "Chat prompt is too large"); return nullptr; }
    std::string prompt(static_cast<size_t>(size), '\0'); e->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(prompt.data()));
    const auto* vocab = llama_model_get_vocab(model);
    int n = -llama_tokenize(vocab, prompt.c_str(), prompt.size(), nullptr, 0, true, true);
    if (n <= 0 || n + count > 8192) { finish(); fail(e, "Conversation exceeds local model context; shorten memory or message"); return nullptr; }
    std::vector<llama_token> tokens(n); llama_tokenize(vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true);
    // Reuse what's already in memory: keep the common start, drop the rest. Models whose memory can't be cut part-way
    // (recurrent / hybrid ones) start over.
    int keep = 0;
    while (keep < (int) cached.size() && keep < n - 1 && cached[keep] == tokens[keep]) keep++;
    if (keep < 32 || !llama_memory_seq_rm(memory, 0, keep, -1)) { llama_memory_clear(memory, true); keep = 0; }
    cached.assign(tokens.begin(), tokens.begin() + keep);
    stats = Stats{}; stats.prompt_tokens = n - keep;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = keep; i < n; i += 512) {
        if (aborted(nullptr) || llama_decode(context, llama_batch_get_one(tokens.data() + i, std::min(512, n - i))) != 0) { cached.clear(); llama_memory_clear(memory, true); finish(); fail(e, "Local inference cancelled, timed out or failed during prefill"); return nullptr; }
        cached.insert(cached.end(), tokens.begin() + i, tokens.begin() + std::min(n, i + 512));
    }
    stats.prompt_ms = ms_since(t0);
    return reply(e, count, temperature, grammar, true);
}

/** The marker that stands for the picture in a prompt for nativeChatImage. */
extern "C" JNIEXPORT jstring JNICALL Java_dev_autom8_ai_LocalChat_nativeMarker(JNIEnv* e, jobject) { return utf(e, mtmd_default_marker()); }

/**
 * Like nativeChat, with one picture (rgb: width*height*3 bytes) where the prompt has the marker. The model's own
 * projector file (mmproj) turns it into tokens. The text before the picture is reused from memory like nativeChat.
 */
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_autom8_ai_LocalChat_nativeChatImage(JNIEnv* e, jobject, jstring path, jstring projector, jbyteArray input, jbyteArray rgb, jint width, jint height, jint count, jfloat temperature, jlong timeout, jlong request, jint accel, jint threads, jstring dir, jbyteArray grammar) {
    std::lock_guard<std::mutex> lock(guard);
    load_backends(string_value(e, dir));
    active.store(request); stop.store(false); deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout);
    auto finish = [&] { active.store(0); };
    const std::string filename = string_value(e, path), mmproj = string_value(e, projector);
    if (!model || filename != loaded_path || accel != loaded_accel || threads != loaded_threads) {
        std::string error;
        if (!load(filename, accel, threads, error)) { finish(); fail(e, error); return nullptr; }
    }
    if (!vision || vision_path != mmproj) {
        unload_vision();
        auto p = mtmd_context_params_default();
        p.use_gpu = loaded_accel != 2 && backend_label.rfind("GPU", 0) == 0;
        p.print_timings = false; p.n_threads = threads; p.warmup = false;
        vision = mtmd_init_from_file(mmproj.c_str(), model, p);
        if (!vision || !mtmd_support_vision(vision)) { unload_vision(); finish(); fail(e, "Cannot load the model's vision file"); return nullptr; }
        vision_path = mmproj;
    }
    llama_set_abort_callback(context, aborted, nullptr);
    auto* memory = llama_get_memory(context);
    const jsize size = e->GetArrayLength(input), pixels = e->GetArrayLength(rgb);
    if (size < 1 || size > 65536) { finish(); fail(e, "Chat prompt is too large"); return nullptr; }
    if (width < 8 || height < 8 || width > 4096 || height > 4096 || pixels != width * height * 3) { finish(); fail(e, "Invalid picture"); return nullptr; }
    std::string prompt(static_cast<size_t>(size), '\0'); e->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(prompt.data()));
    std::vector<unsigned char> data(static_cast<size_t>(pixels)); e->GetByteArrayRegion(rgb, 0, pixels, reinterpret_cast<jbyte*>(data.data()));
    mtmd_bitmap* bitmap = mtmd_bitmap_init(width, height, data.data());
    mtmd_input_chunks* chunks = mtmd_input_chunks_init();
    mtmd_input_text text{prompt.c_str(), prompt.size(), true, true};
    const mtmd_bitmap* bitmaps[] = {bitmap};
    int32_t tokenized = mtmd_tokenize(vision, chunks, &text, bitmaps, 1);
    mtmd_bitmap_free(bitmap);
    auto cleanup = [&] { mtmd_input_chunks_free(chunks); };
    if (tokenized != 0) { cleanup(); finish(); fail(e, "The prompt and picture don't fit together"); return nullptr; }
    const size_t n_chunks = mtmd_input_chunks_size(chunks);
    if (mtmd_helper_get_n_pos(chunks) + count > 8192) { cleanup(); finish(); fail(e, "Conversation exceeds local model context; shorten memory or message"); return nullptr; }
    // Reuse the start of the first text part (the instructions) from memory; everything after it is processed again.
    size_t first = 0; const llama_token* head = nullptr;
    if (n_chunks > 0 && mtmd_input_chunk_get_type(mtmd_input_chunks_get(chunks, 0)) == MTMD_INPUT_CHUNK_TYPE_TEXT) head = mtmd_input_chunk_get_tokens_text(mtmd_input_chunks_get(chunks, 0), &first);
    int keep = 0;
    while (keep < (int) cached.size() && keep < (int) first - 1 && cached[keep] == head[keep]) keep++;
    if (keep < 32 || !llama_memory_seq_rm(memory, 0, keep, -1)) { llama_memory_clear(memory, true); keep = 0; }
    cached.assign(head ? head : nullptr, head ? head + keep : nullptr);
    stats = Stats{}; stats.prompt_tokens = (int) mtmd_helper_get_n_tokens(chunks) - keep;
    auto t0 = std::chrono::steady_clock::now();
    auto broken = [&](const char* why) { cached.clear(); llama_memory_clear(memory, true); cleanup(); finish(); fail(e, why); return nullptr; };
    for (int i = keep; i < (int) first; i += 512) {
        if (aborted(nullptr) || llama_decode(context, llama_batch_get_one(const_cast<llama_token*>(head) + i, std::min(512, (int) first - i))) != 0) return broken("Local inference cancelled, timed out or failed during prefill");
        cached.insert(cached.end(), head + i, head + std::min((int) first, i + 512));
    }
    llama_pos n_past = (llama_pos) first;
    for (size_t c = head ? 1 : 0; c < n_chunks; c++) {
        if (aborted(nullptr)) return broken("Local inference cancelled or timed out");
        llama_pos next = n_past;
        if (mtmd_helper_eval_chunk_single(vision, context, mtmd_input_chunks_get(chunks, c), n_past, 0, 512, c == n_chunks - 1, &next) != 0) return broken("Local model couldn't read the picture");
        n_past = next;
    }
    stats.prompt_ms = ms_since(t0);
    cleanup();
    return reply(e, count, temperature, grammar, false);
}
