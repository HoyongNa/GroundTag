#define _POSIX_C_SOURCE 200809L
#include <jni.h>
#include "gs_tag_kalman.h"

JNIEXPORT void JNICALL
Java_ai_groundstudio_tag_TagNative_resetAll(JNIEnv* env, jobject thiz) {
    (void)env; (void)thiz;
    gs_tag_reset_all();
}

JNIEXPORT void JNICALL
Java_ai_groundstudio_tag_TagNative_resetSlot(JNIEnv* env, jobject thiz, jint slot, jfloat txPower) {
    (void)env; (void)thiz;
    gs_tag_reset_slot((int32_t)slot, (float)txPower);
}

JNIEXPORT void JNICALL
Java_ai_groundstudio_tag_TagNative_onRssi(
    JNIEnv* env,
    jobject thiz,
    jint slot,
    jfloat rssiDbm,
    jlong nowMs,
    jfloatArray outEval
) {
    (void)thiz;
    gs_tag_eval_t ev = {0};
    gs_tag_on_rssi((int32_t)slot, (float)rssiDbm, (int64_t)nowMs, &ev);
    if (outEval && (*env)->GetArrayLength(env, outEval) >= 5) {
        jfloat arr[5] = {
            ev.rssi_hat,
            ev.dist_m,
            (jfloat)ev.zone,
            (jfloat)ev.fire_departure_alert,
            (jfloat)ev.proximity_pct
        };
        (*env)->SetFloatArrayRegion(env, outEval, 0, 5, arr);
    }
}

JNIEXPORT void JNICALL
Java_ai_groundstudio_tag_TagNative_tick(
    JNIEnv* env,
    jobject thiz,
    jint slot,
    jlong nowMs,
    jlong timeoutMs,
    jfloatArray outEval
) {
    (void)thiz;
    gs_tag_eval_t ev = {0};
    gs_tag_tick((int32_t)slot, (int64_t)nowMs, (int64_t)timeoutMs, &ev);
    if (outEval && (*env)->GetArrayLength(env, outEval) >= 5) {
        jfloat arr[5] = {
            ev.rssi_hat,
            ev.dist_m,
            (jfloat)ev.zone,
            (jfloat)ev.fire_departure_alert,
            (jfloat)ev.proximity_pct
        };
        (*env)->SetFloatArrayRegion(env, outEval, 0, 5, arr);
    }
}
