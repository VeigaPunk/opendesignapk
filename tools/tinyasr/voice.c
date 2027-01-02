// The door between the apps' Kotlin (com.opdapk.core.voice.Native) and TinyASR's C interface.
// Every call for one model or session comes from one thread; see Voice.kt.
#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"
#include "tinylid.h"

#define DOOR(type, name) JNIEXPORT type JNICALL Java_com_opdapk_core_voice_Native_##name

static void fail(JNIEnv *env, const char *why) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type != NULL) (*env)->ThrowNew(env, type, why);
}

// Java's own UTF-8 is not the standard one, so text crosses as bytes.
static jbyteArray bytes(JNIEnv *env, const char *text) {
    if (text == NULL) text = "[]";
    jsize length = (jsize)strlen(text);
    jbyteArray out = (*env)->NewByteArray(env, length);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, length, (const jbyte *)text);
    return out;
}

// 16-bit samples as the floats the library takes. NULL, with an exception pending, when it cannot be done.
static float *floats(JNIEnv *env, jshortArray samples, jint count) {
    if (count < 0 || count > (*env)->GetArrayLength(env, samples)) {
        fail(env, "More samples than there are");
        return NULL;
    }
    float *out = malloc(sizeof(float) * (size_t)(count > 0 ? count : 1));
    jshort *in = out == NULL ? NULL : (*env)->GetPrimitiveArrayCritical(env, samples, NULL);
    if (in == NULL) {
        free(out);
        if (!(*env)->ExceptionCheck(env)) fail(env, "Out of memory");
        return NULL;
    }
    for (jint i = 0; i < count; i++) out[i] = (float)in[i] / 32768.0f;
    (*env)->ReleasePrimitiveArrayCritical(env, samples, in, JNI_ABORT);
    return out;
}

// Keeps the calling thread on the fastest cores and says how many there are, as tinyasr.h advises. 0: unknown.
DOOR(jint, pin)(JNIEnv *env, jclass type) {
    (void)env, (void)type;
    int speed[CPU_SETSIZE], cores = 0, top = 0, fast = 0;
    for (; cores < CPU_SETSIZE; cores++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", cores);
        FILE *file = fopen(path, "r");
        if (file == NULL) break;
        if (fscanf(file, "%d", &speed[cores]) != 1) speed[cores] = 0;
        fclose(file);
        if (speed[cores] > top) top = speed[cores];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < cores; i++) {
        if (top > 0 && speed[i] * 10 >= top * 9) {
            CPU_SET(i, &set);
            fast++;
        }
    }
    return fast > 0 && sched_setaffinity(0, sizeof set, &set) == 0 ? fast : 0;
}

DOOR(jlong, open)(JNIEnv *env, jclass type, jstring pack, jstring vad, jint threads) {
    (void)type;
    char why[512] = "The language could not be opened";
    const char *pack_path = (*env)->GetStringUTFChars(env, pack, NULL);
    const char *vad_path = pack_path == NULL ? NULL : (*env)->GetStringUTFChars(env, vad, NULL);
    tinyasr_models *models = vad_path == NULL ? NULL : tinyasr_load_file(pack_path, vad_path, why, sizeof why);
    if (pack_path != NULL) (*env)->ReleaseStringUTFChars(env, pack, pack_path);
    if (vad_path != NULL) (*env)->ReleaseStringUTFChars(env, vad, vad_path);
    if (models == NULL) {
        if (!(*env)->ExceptionCheck(env)) fail(env, why);
        return 0;
    }
    if (threads > 1) tinyasr_set_threads(models, (uint32_t)threads);
    return (jlong)(intptr_t)models;
}

DOOR(void, close)(JNIEnv *env, jclass type, jlong models) {
    (void)env, (void)type;
    tinyasr_free((tinyasr_models *)(intptr_t)models);
}

DOOR(jlong, start)(JNIEnv *env, jclass type, jlong models, jstring language) {
    (void)type;
    char why[512] = "The language could not be started";
    const char *code = (*env)->GetStringUTFChars(env, language, NULL);
    if (code == NULL) return 0;
    tinyasr_session *session = tinyasr_session_new((tinyasr_models *)(intptr_t)models, code, NULL, 0, 0, why, sizeof why);
    (*env)->ReleaseStringUTFChars(env, language, code);
    if (session == NULL) fail(env, why);
    return (jlong)(intptr_t)session;
}

DOOR(jbyteArray, push)(JNIEnv *env, jclass type, jlong session, jshortArray samples, jint count) {
    (void)type;
    float *audio = floats(env, samples, count);
    if (audio == NULL) return NULL;
    const char *events = tinyasr_session_push((tinyasr_session *)(intptr_t)session, audio, (size_t)count);
    free(audio);
    return bytes(env, events);
}

DOOR(jbyteArray, finish)(JNIEnv *env, jclass type, jlong session) {
    (void)type;
    return bytes(env, tinyasr_session_finish((tinyasr_session *)(intptr_t)session));
}

DOOR(void, end)(JNIEnv *env, jclass type, jlong session) {
    (void)env, (void)type;
    tinyasr_session_free((tinyasr_session *)(intptr_t)session);
}

DOOR(jlong, openDetector)(JNIEnv *env, jclass type, jbyteArray model, jbyteArray vad, jint threads) {
    (void)type;
    jsize model_length = (*env)->GetArrayLength(env, model), vad_length = (*env)->GetArrayLength(env, vad);
    jbyte *model_bytes = (*env)->GetByteArrayElements(env, model, NULL);
    jbyte *vad_bytes = model_bytes == NULL ? NULL : (*env)->GetByteArrayElements(env, vad, NULL);
    TinylidModel *detector = vad_bytes == NULL ? NULL : tinylid_load((const uint8_t *)model_bytes, (size_t)model_length);
    if (detector != NULL && tinylid_set_vad(detector, (const uint8_t *)vad_bytes, (size_t)vad_length) != 0) {
        tinylid_free(detector);
        detector = NULL;
    }
    if (model_bytes != NULL) (*env)->ReleaseByteArrayElements(env, model, model_bytes, JNI_ABORT);
    if (vad_bytes != NULL) (*env)->ReleaseByteArrayElements(env, vad, vad_bytes, JNI_ABORT);
    if (detector == NULL) {
        if (!(*env)->ExceptionCheck(env)) fail(env, "The language detection could not be opened");
        return 0;
    }
    if (threads > 1) tinylid_set_threads(detector, (uint32_t)threads);
    return (jlong)(intptr_t)detector;
}

DOOR(void, closeDetector)(JNIEnv *env, jclass type, jlong detector) {
    (void)env, (void)type;
    tinylid_free((TinylidModel *)(intptr_t)detector);
}

// How many of the samples are speech.
DOOR(jint, speech)(JNIEnv *env, jclass type, jlong detector, jshortArray samples, jint count) {
    (void)type;
    float *audio = floats(env, samples, count);
    if (audio == NULL) return 0;
    float *spoken = malloc(sizeof(float) * (size_t)(count > 0 ? count : 1));
    int64_t found = spoken == NULL ? 0 : tinylid_speech((const TinylidModel *)(intptr_t)detector, audio, (size_t)count, spoken);
    free(spoken);
    free(audio);
    return found > 0 ? (jint)found : 0;
}

// "code probability" for the likeliest of the candidates, or nothing when nobody speaks.
DOOR(jbyteArray, detect)(JNIEnv *env, jclass type, jlong detector, jshortArray samples, jint count, jstring candidates) {
    (void)type;
    const char *codes = (*env)->GetStringUTFChars(env, candidates, NULL);
    if (codes == NULL) return NULL;
    float *audio = floats(env, samples, count);
    char language[64] = "", answer[96] = "";
    float sure = 0;
    if (audio != NULL && tinylid_detect((const TinylidModel *)(intptr_t)detector, audio, (size_t)count, codes, language, sizeof language, &sure) == 1) {
        snprintf(answer, sizeof answer, "%s %d", language, (int)(sure * 1000));
    }
    free(audio);
    (*env)->ReleaseStringUTFChars(env, candidates, codes);
    return (*env)->ExceptionCheck(env) ? NULL : bytes(env, answer);
}
