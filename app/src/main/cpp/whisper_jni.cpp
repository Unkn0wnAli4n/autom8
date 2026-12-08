// On-device speech-to-text with whisper.cpp, sharing the ggml backends loaded for local chat.
#include <jni.h>
#include <whisper.h>
#include <ggml-backend.h>
#include <android/log.h>
#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <vector>

#define TAG "Autom8Whisper"
namespace {
std::mutex guard;
whisper_context* ctx = nullptr;
std::string loaded;
bool loaded_gpu = false;
std::atomic<bool> stop{false};
std::chrono::steady_clock::time_point deadline;
std::once_flag backends;

std::string str(JNIEnv* e, jstring s) { if (!s) return {}; const char* p = e->GetStringUTFChars(s, nullptr); std::string v(p ? p : ""); if (p) e->ReleaseStringUTFChars(s, p); return v; }
void fail(JNIEnv* e, const std::string& m) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), m.c_str()); }
bool aborted(void*) { return stop.load() || std::chrono::steady_clock::now() >= deadline; }
std::string json_escape(const std::string& s) {
    std::string o; o.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) { case '"': o += "\\\""; break; case '\\': o += "\\\\"; break; case '\n': o += "\\n"; break; case '\r': o += "\\r"; break; case '\t': o += "\\t"; break;
            default: if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); o += b; } else o += (char)c; }
    }
    return o;
}
}

extern "C" JNIEXPORT void JNICALL Java_dev_autom8_speech_Transcriber_nativeCancel(JNIEnv*, jobject) { stop.store(true); }
extern "C" JNIEXPORT void JNICALL Java_dev_autom8_speech_Transcriber_nativeUnload(JNIEnv*, jobject) { std::lock_guard<std::mutex> l(guard); if (ctx) { whisper_free(ctx); ctx = nullptr; loaded.clear(); } }

/** Returns JSON: {"text":…, "language":…, "segments":[{"start":ms,"end":ms,"text":…}]} */
extern "C" JNIEXPORT jstring JNICALL Java_dev_autom8_speech_Transcriber_nativeTranscribe(JNIEnv* e, jobject, jstring jmodel, jfloatArray jpcm, jstring jlang, jboolean translate, jint threads, jlong timeoutMs, jboolean gpu, jstring jlibDir, jstring jprompt) {
    std::lock_guard<std::mutex> l(guard);
    std::string libDir = str(e, jlibDir);
    std::call_once(backends, [&] { if (ggml_backend_reg_count() == 0) ggml_backend_load_all_from_path(libDir.c_str()); });
    std::string model = str(e, jmodel);
    if (!ctx || loaded != model || loaded_gpu != (bool)gpu) {
        if (ctx) { whisper_free(ctx); ctx = nullptr; }
        auto cp = whisper_context_default_params();
        cp.use_gpu = gpu; cp.flash_attn = true;
        ctx = whisper_init_from_file_with_params(model.c_str(), cp);
        if (!ctx) { fail(e, "Couldn't load the transcription model. Re-download it in Settings → Speech."); return nullptr; }
        loaded = model; loaded_gpu = gpu;
    }
    jsize n = e->GetArrayLength(jpcm);
    std::vector<float> pcm(n);
    e->GetFloatArrayRegion(jpcm, 0, n, pcm.data());
    std::string lang = str(e, jlang), prompt = str(e, jprompt);

    auto p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads; p.translate = translate; p.print_progress = false; p.print_realtime = false; p.print_timestamps = false; p.print_special = false;
    p.language = lang.empty() ? "auto" : lang.c_str(); p.detect_language = false;
    p.no_context = true; p.suppress_blank = true; p.single_segment = false;
    if (!prompt.empty()) p.initial_prompt = prompt.c_str();
    stop.store(false); deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs);
    p.abort_callback = aborted; p.abort_callback_user_data = nullptr;
    auto t0 = std::chrono::steady_clock::now();
    int rc = whisper_full(ctx, p, pcm.data(), (int)pcm.size());
    if (rc != 0) { fail(e, aborted(nullptr) ? "Transcription was cancelled or timed out" : "Transcription failed (" + std::to_string(rc) + ")"); return nullptr; }
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    std::string text, segs;
    int count = whisper_full_n_segments(ctx);
    for (int i = 0; i < count; i++) {
        std::string t = whisper_full_get_segment_text(ctx, i);
        text += t;
        if (i) segs += ",";
        segs += "{\"start\":" + std::to_string(whisper_full_get_segment_t0(ctx, i) * 10) + ",\"end\":" + std::to_string(whisper_full_get_segment_t1(ctx, i) * 10) + ",\"text\":\"" + json_escape(t) + "\"}";
    }
    int lid = whisper_full_lang_id(ctx);
    std::string out = "{\"text\":\"" + json_escape(text) + "\",\"language\":\"" + (lid >= 0 ? whisper_lang_str(lid) : "") + "\",\"ms\":" + std::to_string((long)ms) + ",\"segments\":[" + segs + "]}";
    __android_log_print(ANDROID_LOG_INFO, TAG, "transcribed %.1f s of audio in %.0f ms", pcm.size() / 16000.0, ms);
    return e->NewStringUTF(out.c_str());
}
