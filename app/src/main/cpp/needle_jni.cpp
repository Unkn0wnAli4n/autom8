#ifdef AUTOM8_NEEDLE
#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <mutex>
#include <string>
#include <vector>
#include <cstring>
#include <cstdlib>
#include "needle.h"

namespace {
std::mutex engine_mutex;
void* model = MAP_FAILED;
bool ready = false;
bool load_failed = false;
void fail(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
std::string utf8(JNIEnv* env, jstring s) {
    const char* p = env->GetStringUTFChars(s, nullptr);
    if (!p) return {};
    std::string result(p);
    env->ReleaseStringUTFChars(s, p);
    return result;
}
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_autom8_ai_NeedleEngine_nativeInit(JNIEnv* env, jobject, jstring path, jstring schemas) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    if (load_failed) { fail(env, "Model load previously failed; restart the app"); return -1; }
    setenv("NEEDLE_TELEMETRY", "0", 1);
    setenv("DO_NOT_TRACK", "1", 1);
    const std::string filename = utf8(env, path);
    const std::string tools = utf8(env, schemas);
    if (env->ExceptionCheck()) return -1;
    if (model == MAP_FAILED) {
        int fd = open(filename.c_str(), O_RDONLY | O_CLOEXEC);
        struct stat info{};
        if (fd < 0) { fail(env, "Cannot open verified model"); return -1; }
        if (fstat(fd, &info) != 0 || info.st_size != 35335380) {
            close(fd); fail(env, "Unexpected model size"); return -1;
        }
        model = mmap(nullptr, info.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (model == MAP_FAILED) { fail(env, "Model mmap failed"); return -1; }
        // Keep the mapping for the process lifetime: the official API may borrow it.
        int rc = needle_load(static_cast<const unsigned char*>(model), info.st_size);
        if (rc < 0) { load_failed = true; fail(env, needle_last_error()); return rc; }
    }
    int prefix = needle_init("", tools.c_str(), nullptr);
    if (prefix < 0) { fail(env, needle_last_error()); return prefix; }
    ready = true;
    return prefix;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_autom8_ai_NeedleEngine_nativeComplete(JNIEnv* env, jobject, jbyteArray prompt) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    if (!ready) { fail(env, "Model not initialised"); return nullptr; }
    const jsize size = env->GetArrayLength(prompt);
    if (size < 1 || size > 16384) { fail(env, "Invalid UTF-8 input size"); return nullptr; }
    std::string text(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(prompt, 0, size, reinterpret_cast<jbyte*>(text.data()));
    if (env->ExceptionCheck()) return nullptr;
    if (text.find('\0') != std::string::npos) { fail(env, "NUL in model input"); return nullptr; }
    needle_reset(); // Each Stage B request is independent; no cross-task history.
    std::vector<char> out(65536, '\0');
    int rc = needle_complete(text.c_str(), nullptr, 0, 128, out.data(), out.size());
    if (rc < 0) { fail(env, needle_last_error()); return nullptr; }
    const size_t length = strnlen(out.data(), out.size());
    if (length == out.size()) { fail(env, "Unterminated native output"); return nullptr; }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(length));
    if (result) env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte*>(out.data()));
    return result;
}

// The static part of a request: facts about the situation (the "system" turn) and the tools on offer.
extern "C" JNIEXPORT jint JNICALL
Java_dev_autom8_ai_NeedleEngine_nativePrefix(JNIEnv* env, jobject, jstring system, jstring schemas) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    if (!ready) { fail(env, "Model not initialised"); return -1; }
    const std::string facts = utf8(env, system);
    const std::string tools = utf8(env, schemas);
    if (env->ExceptionCheck()) return -1;
    int prefix = needle_init(facts.c_str(), tools.c_str(), nullptr);
    if (prefix < 0) { fail(env, needle_last_error()); return prefix; }
    return prefix;
}

// A sentence vector for a piece of text (for matching by meaning without generating anything).
extern "C" JNIEXPORT jfloatArray JNICALL
Java_dev_autom8_ai_NeedleEngine_nativeEmbed(JNIEnv* env, jobject, jbyteArray input) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    if (!ready) { fail(env, "Model not initialised"); return nullptr; }
    const jsize size = env->GetArrayLength(input);
    if (size < 1 || size > 4096) { fail(env, "Invalid text size"); return nullptr; }
    std::string text(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(text.data()));
    if (env->ExceptionCheck()) return nullptr;
    int n = needle_embed(text.c_str(), nullptr, 0, nullptr, 0);
    if (n <= 0 || n > 65536) { fail(env, n < 0 ? needle_last_error() : "No embedding"); return nullptr; }
    std::vector<float> out(static_cast<size_t>(n));
    int rc = needle_embed(text.c_str(), nullptr, 0, out.data(), n);
    if (rc < 0) { fail(env, needle_last_error()); return nullptr; }
    jfloatArray result = env->NewFloatArray(n);
    if (result) env->SetFloatArrayRegion(result, 0, n, out.data());
    return result;
}

#else
#include <jni.h>
extern "C" JNIEXPORT jint JNICALL Java_dev_autom8_ai_NeedleEngine_nativePrefix(JNIEnv* e,jobject,jstring,jstring){e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"Needle requires ARM64");return -1;}
extern "C" JNIEXPORT jfloatArray JNICALL Java_dev_autom8_ai_NeedleEngine_nativeEmbed(JNIEnv*,jobject,jbyteArray){return nullptr;}
extern "C" JNIEXPORT jint JNICALL Java_dev_autom8_ai_NeedleEngine_nativeInit(JNIEnv* e,jobject,jstring,jstring){e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"Needle requires ARM64");return -1;}
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_autom8_ai_NeedleEngine_nativeComplete(JNIEnv*,jobject,jbyteArray){return nullptr;}
#endif
