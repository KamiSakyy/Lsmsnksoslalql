#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "unseal.h"
#include "vault_pepper.h" /* generated: defines VAULT_PEPPER_IS_PLACEHOLDER */

/*
 * Thin JNI wrapper. Only the plaintext site ever crosses into Java - the
 * AES-256 key is assembled from the share libraries and wiped inside
 * libvaultcore.so, so it is never visible in the DEX or in a Java heap dump.
 */

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_htmlvault_site_VaultNative_nativeUnseal(JNIEnv* env, jclass, jbyteArray blob) {
    if (blob == NULL) return NULL;
    jsize blob_len = env->GetArrayLength(blob);
    jbyte* raw = env->GetByteArrayElements(blob, NULL);
    if (raw == NULL) return NULL;

    uint8_t* plain = NULL;
    size_t plain_len = 0;
    int flags = 0;
    int rc = vault_unseal(reinterpret_cast<const uint8_t*>(raw), static_cast<size_t>(blob_len),
                          &plain, &plain_len, &flags);
    env->ReleaseByteArrayElements(blob, raw, JNI_ABORT);

    if (rc != 0 || plain == NULL) return NULL;

    jbyteArray result = env->NewByteArray(static_cast<jsize>(plain_len));
    if (result != NULL) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(plain_len),
                                reinterpret_cast<const jbyte*>(plain));
    }
    memset(plain, 0, plain_len);
    free(plain);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_htmlvault_site_VaultNative_nativeLastError(JNIEnv* env, jclass) {
    const char* msg = vault_last_error();
    return env->NewStringUTF(msg != NULL && msg[0] != 0 ? msg : "unknown native error");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_htmlvault_site_VaultNative_nativeProbeShares(JNIEnv* env, jclass, jint count) {
    return static_cast<jint>(vault_probe_shares(static_cast<int>(count)));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_htmlvault_site_VaultNative_nativePlaceholderPepper(JNIEnv* env, jclass) {
#ifdef VAULT_PEPPER_IS_PLACEHOLDER
    return 1;
#else
    return 0;
#endif
}
