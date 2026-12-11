/* libqr.so: распознавание QR (quirc) для KeyGram. Вход — яркость (Y-плоскость NV21 из превью камеры
 * или серая картинка), выход — байты первого распознанного кода или null. Вызывать из одного потока. */
#include <jni.h>
#include <string.h>
#include "quirc/quirc.h"

static struct quirc *q;

JNIEXPORT jbyteArray JNICALL
Java_com_metrolist_android_xray_Qr_decode(JNIEnv *env, jclass cls, jbyteArray gray, jint w, jint h) {
    if (w <= 0 || h <= 0 || (*env)->GetArrayLength(env, gray) < w * h) return NULL;
    if (!q && !(q = quirc_new())) return NULL;
    int qw, qh;
    quirc_begin(q, &qw, &qh);
    if (qw != w || qh != h) {
        if (quirc_resize(q, w, h) < 0) return NULL;
    }
    uint8_t *buf = quirc_begin(q, &qw, &qh);
    (*env)->GetByteArrayRegion(env, gray, 0, w * h, (jbyte *)buf);
    quirc_end(q);

    int n = quirc_count(q);
    static struct quirc_code code;
    static struct quirc_data data;
    for (int i = 0; i < n; i++) {
        quirc_extract(q, i, &code);
        quirc_decode_error_t err = quirc_decode(&code, &data);
        if (err == QUIRC_ERROR_DATA_ECC) { /* зеркальный код (фронтальная камера, экран) */
            quirc_flip(&code);
            err = quirc_decode(&code, &data);
        }
        if (err) continue;
        jbyteArray out = (*env)->NewByteArray(env, data.payload_len);
        if (out) (*env)->SetByteArrayRegion(env, out, 0, data.payload_len, (const jbyte *)data.payload);
        return out;
    }
    return NULL;
}

/* Все коды кадра (токен Metrolist идёт сеткой мелких кодов): массив байтов каждого распознанного или null. */
JNIEXPORT jobjectArray JNICALL
Java_com_metrolist_android_xray_Qr_decodeAll(JNIEnv *env, jclass cls, jbyteArray gray, jint w, jint h) {
    if (w <= 0 || h <= 0 || (*env)->GetArrayLength(env, gray) < w * h) return NULL;
    if (!q && !(q = quirc_new())) return NULL;
    int qw, qh;
    quirc_begin(q, &qw, &qh);
    if (qw != w || qh != h) {
        if (quirc_resize(q, w, h) < 0) return NULL;
    }
    uint8_t *buf = quirc_begin(q, &qw, &qh);
    (*env)->GetByteArrayRegion(env, gray, 0, w * h, (jbyte *)buf);
    quirc_end(q);

    int n = quirc_count(q), ok = 0;
    if (n <= 0) return NULL;
    jclass bytes = (*env)->FindClass(env, "[B");
    jobjectArray out = bytes ? (*env)->NewObjectArray(env, n, bytes, NULL) : NULL;
    if (!out) return NULL;
    static struct quirc_code code;
    static struct quirc_data data;
    for (int i = 0; i < n; i++) {
        quirc_extract(q, i, &code);
        quirc_decode_error_t err = quirc_decode(&code, &data);
        if (err == QUIRC_ERROR_DATA_ECC) {
            quirc_flip(&code);
            err = quirc_decode(&code, &data);
        }
        if (err) continue;
        jbyteArray b = (*env)->NewByteArray(env, data.payload_len);
        if (!b) return NULL;
        (*env)->SetByteArrayRegion(env, b, 0, data.payload_len, (const jbyte *)data.payload);
        (*env)->SetObjectArrayElement(env, out, ok++, b);
        (*env)->DeleteLocalRef(env, b);
    }
    return ok ? out : NULL;
}

JNIEXPORT void JNICALL
Java_com_metrolist_android_xray_Qr_release(JNIEnv *env, jclass cls) {
    if (q) {
        quirc_destroy(q);
        q = NULL;
    }
}
