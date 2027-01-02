#include <jni.h>

#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include "lvdou/lvdou_engine.hpp"
#include "zhima/zhima_g2p_engine.hpp"

extern "C" {
#include "kanti/kt.h"
}

namespace {

std::mutex g_tts_mutex;
lvdou::Model g_lvdou_model;
zhima::G2PModel g_g2p_model;
bool g_kanti_initialized = false;

void kanti_collect_sink(const int16_t* pcm, int n, void* user) {
    if (!pcm || n <= 0 || !user) return;
    auto* buf = static_cast<std::vector<int16_t>*>(user);
    buf->insert(buf->end(), pcm, pcm + n);
}

jshortArray to_jshort_array(JNIEnv* env, const std::vector<int16_t>& pcm) {
    jshortArray arr = env->NewShortArray(static_cast<jsize>(pcm.size()));
    if (!arr) return nullptr;
    if (!pcm.empty()) {
        env->SetShortArrayRegion(
            arr,
            0,
            static_cast<jsize>(pcm.size()),
            reinterpret_cast<const jshort*>(pcm.data())
        );
    }
    return arr;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_rho_platform_NativeTtsBridge_nativeInitChinese(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray lvdouBytes,
    jbyteArray g2pBytes
) {
    if (!lvdouBytes || !g2pBytes) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_tts_mutex);
    if (g_lvdou_model.loaded && g_g2p_model.loaded) return JNI_TRUE;

    jsize lvdouLen = env->GetArrayLength(lvdouBytes);
    jsize g2pLen = env->GetArrayLength(g2pBytes);
    jbyte* lvdouPtr = env->GetByteArrayElements(lvdouBytes, nullptr);
    jbyte* g2pPtr = env->GetByteArrayElements(g2pBytes, nullptr);
    bool ok = false;
    if (lvdouPtr && g2pPtr) {
        bool okLvdou = lvdou::load(
            g_lvdou_model,
            reinterpret_cast<const uint8_t*>(lvdouPtr),
            static_cast<int>(lvdouLen)
        );
        bool okG2p = okLvdou && g_g2p_model.load_mem(
            reinterpret_cast<const uint8_t*>(g2pPtr),
            static_cast<int>(g2pLen)
        );
        ok = okLvdou && okG2p;
        if (!ok) {
            g_lvdou_model.clear();
            g_g2p_model.clear();
        }
    }
    if (lvdouPtr) env->ReleaseByteArrayElements(lvdouBytes, lvdouPtr, JNI_ABORT);
    if (g2pPtr) env->ReleaseByteArrayElements(g2pBytes, g2pPtr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_rho_platform_NativeTtsBridge_nativeInitEnglish(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    std::lock_guard<std::mutex> lock(g_tts_mutex);
    if (!g_kanti_initialized) {
        kt_init();
        g_kanti_initialized = true;
    }
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_app_rho_platform_NativeTtsBridge_nativeTextToPinyin(
    JNIEnv* env,
    jobject /* thiz */,
    jstring text
) {
    if (!text) return env->NewStringUTF("");
    const char* utf = env->GetStringUTFChars(text, nullptr);
    if (!utf) return env->NewStringUTF("");
    std::string out;
    {
        std::lock_guard<std::mutex> lock(g_tts_mutex);
        if (g_g2p_model.loaded) {
            zhima::convert(g_g2p_model, utf, out);
        }
    }
    env->ReleaseStringUTFChars(text, utf);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jshortArray JNICALL
Java_app_rho_platform_NativeTtsBridge_nativeSynthesizeChinesePinyin(
    JNIEnv* env,
    jobject /* thiz */,
    jstring pinyin,
    jfloatArray voiceParams,
    jint seed
) {
    if (!pinyin || !voiceParams || env->GetArrayLength(voiceParams) < 7) return nullptr;
    jfloat params[7] = {};
    env->GetFloatArrayRegion(voiceParams, 0, 7, params);
    const char* utf = env->GetStringUTFChars(pinyin, nullptr);
    if (!utf) return nullptr;

    lvdou::VoiceParams vp;
    vp.speed = params[0];
    vp.pitch = params[1];
    vp.range = params[2];
    vp.tract = params[3];
    vp.cord = params[4];
    vp.air = params[5];
    vp.shake = params[6];

    std::vector<int16_t> pcm;
    bool ok = false;
    {
        std::lock_guard<std::mutex> lock(g_tts_mutex);
        ok = lvdou::synthesize(g_lvdou_model, utf, vp, static_cast<uint32_t>(seed), pcm);
    }
    env->ReleaseStringUTFChars(pinyin, utf);
    if (!ok || pcm.empty()) return nullptr;
    return to_jshort_array(env, pcm);
}

JNIEXPORT jshortArray JNICALL
Java_app_rho_platform_NativeTtsBridge_nativeSynthesizeEnglish(
    JNIEnv* env,
    jobject /* thiz */,
    jstring text,
    jfloat speed,
    jint seed
) {
    if (!text) return nullptr;
    const char* utf = env->GetStringUTFChars(text, nullptr);
    if (!utf) return nullptr;

    std::vector<int16_t> pcm;
    int written = -1;
    {
        std::lock_guard<std::mutex> lock(g_tts_mutex);
        if (!g_kanti_initialized) {
            kt_init();
            g_kanti_initialized = true;
        }
        kt_speed(speed);
        pcm.reserve(24000 * 4);
        written = kt_say(utf, static_cast<uint32_t>(seed), kanti_collect_sink, &pcm);
    }
    env->ReleaseStringUTFChars(text, utf);
    if (written <= 0 || pcm.empty()) return nullptr;
    return to_jshort_array(env, pcm);
}

}  // extern "C"
