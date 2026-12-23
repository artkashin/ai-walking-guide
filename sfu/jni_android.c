#include <jni.h>
#include "_cgo_export.h"

#define API(method) JNICALL Java_com_artkashin_aiwalkingguide_group_NativeSfu_##method
JNIEXPORT jlong API(open)(JNIEnv *env, jobject self, jstring address) {
    const char *ip = (*env)->GetStringUTFChars(env, address, NULL);
    if (!ip) return 0;
    jlong id = guideOpen((char *)ip);
    (*env)->ReleaseStringUTFChars(env, address, ip);
    return id;
}
JNIEXPORT void API(close)(JNIEnv *env, jobject self, jlong id) {
    guideClose(id);
}
JNIEXPORT void API(selectSource)(JNIEnv *env, jobject self, jlong id, jint epoch, jboolean mixed) {
    guideSelect(id, epoch, mixed);
}
JNIEXPORT jlong API(stats)(JNIEnv *env, jobject self, jlong id) {
    return guideStats(id);
}
JNIEXPORT jboolean API(frame)(JNIEnv *env, jobject self, jlong id, jint epoch, jint kind, jlong ts, jbyteArray bytes) {
    jsize n = (*env)->GetArrayLength(env, bytes);
    if (n <= 0 || n > 1275) return JNI_FALSE;
    jbyte body[1275];
    (*env)->GetByteArrayRegion(env, bytes, 0, n, body);
    return guideFrame(id, epoch, kind, ts, body, n);
}
JNIEXPORT jstring API(offer)(JNIEnv *env, jobject self, jlong id, jstring peer, jstring sdp) {
    const char *ip = (*env)->GetStringUTFChars(env, peer, NULL);
    if (!ip) return NULL;
    const char *raw = (*env)->GetStringUTFChars(env, sdp, NULL);
    char *result = raw ? guideOffer(id, (char *)ip, (char *)raw) : NULL;
    if (raw) (*env)->ReleaseStringUTFChars(env, sdp, raw);
    (*env)->ReleaseStringUTFChars(env, peer, ip);
    jstring answer = result ? (*env)->NewStringUTF(env, result) : NULL;
    free(result);
    return answer;
}
