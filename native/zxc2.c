/* ZX-SMS: мост к Codec2 (JNI для Android и экспорт для WebAssembly). Приложение создал GeX, г. Севастополь, 2026. */
#include <stdlib.h>
#include <string.h>
#include "codec2.h"

/* Кодировать PCM 8 кГц 16 бит: n сэмплов -> кадры подряд. Возвращает число кадров. */
int zx_encode(int mode, const short *pcm, int n, unsigned char *out, int maxFrames) {
    struct CODEC2 *c = codec2_create(mode);
    if (!c) return -1;
    int spf = codec2_samples_per_frame(c), bpf = codec2_bytes_per_frame(c);
    int frames = 0;
    short *buf = (short *)malloc(sizeof(short) * spf);
    for (int pos = 0; pos < n && frames < maxFrames; pos += spf) {
        int len = n - pos < spf ? n - pos : spf;
        memset(buf, 0, sizeof(short) * spf);
        memcpy(buf, pcm + pos, sizeof(short) * len);
        codec2_encode(c, out + frames * bpf, buf);
        frames++;
    }
    free(buf);
    codec2_destroy(c);
    return frames;
}

/* Декодировать кадры -> PCM. Возвращает число сэмплов. */
int zx_decode(int mode, const unsigned char *in, int frames, short *pcm) {
    struct CODEC2 *c = codec2_create(mode);
    if (!c) return -1;
    int spf = codec2_samples_per_frame(c), bpf = codec2_bytes_per_frame(c);
    for (int k = 0; k < frames; k++) codec2_decode(c, pcm + k * spf, in + k * bpf);
    codec2_destroy(c);
    return frames * spf;
}

int zx_bytes_per_frame(int mode) { struct CODEC2 *c = codec2_create(mode); int b = codec2_bytes_per_frame(c); codec2_destroy(c); return b; }
int zx_samples_per_frame(int mode) { struct CODEC2 *c = codec2_create(mode); int s = codec2_samples_per_frame(c); codec2_destroy(c); return s; }
void *zx_malloc(int n) { return malloc(n); }
void zx_free(void *p) { free(p); }

#ifdef __ANDROID__
#include <jni.h>
JNIEXPORT jbyteArray JNICALL Java_ru_pokrova_zxsms_Codec2_encode(JNIEnv *env, jclass cls, jint mode, jshortArray jpcm) {
    jsize n = (*env)->GetArrayLength(env, jpcm);
    int bpf = zx_bytes_per_frame(mode), spf = zx_samples_per_frame(mode);
    int maxF = (n + spf - 1) / spf;
    unsigned char *out = (unsigned char *)malloc(maxF * bpf + 1);
    jshort *pcm = (*env)->GetShortArrayElements(env, jpcm, NULL);
    int f = zx_encode(mode, pcm, n, out, maxF);
    (*env)->ReleaseShortArrayElements(env, jpcm, pcm, JNI_ABORT);
    jbyteArray res = (*env)->NewByteArray(env, f * bpf);
    (*env)->SetByteArrayRegion(env, res, 0, f * bpf, (jbyte *)out);
    free(out);
    return res;
}
JNIEXPORT jshortArray JNICALL Java_ru_pokrova_zxsms_Codec2_decode(JNIEnv *env, jclass cls, jint mode, jbyteArray jin) {
    jsize n = (*env)->GetArrayLength(env, jin);
    int bpf = zx_bytes_per_frame(mode), spf = zx_samples_per_frame(mode);
    int frames = n / bpf;
    short *pcm = (short *)malloc(sizeof(short) * frames * spf + 2);
    jbyte *in = (*env)->GetByteArrayElements(env, jin, NULL);
    zx_decode(mode, (unsigned char *)in, frames, pcm);
    (*env)->ReleaseByteArrayElements(env, jin, in, JNI_ABORT);
    jshortArray res = (*env)->NewShortArray(env, frames * spf);
    (*env)->SetShortArrayRegion(env, res, 0, frames * spf, pcm);
    free(pcm);
    return res;
}
#endif
