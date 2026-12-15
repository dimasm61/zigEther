/*
 * Thin JNI bridge between the Java VpnService and libsoftether.so (SoftEtherZig).
 *
 * Built with the NDK clang for armeabi-v7a / API 21 and packaged next to
 * libsoftether.so in the APK.  Keep this file dumb: no policy, no threading,
 * no packet handling - Java owns all of that.
 */

#include <jni.h>
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
#include <errno.h>
#include <time.h>
#include <unistd.h>
#include <netdb.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <poll.h>
#include <android/log.h>

#include "softether.h"

/*
 * The shipped include/softether.h is behind the actual FFI exports: these five
 * symbols exist in libsoftether.so (src/ffi.zig) but are not declared yet.
 * Declared here instead of patching the vendored header.
 */
extern void softether_set_android_protect(int (*cb)(int fd));
extern void softether_set_client_identity(const char *hostname, const char *os_name, const char *os_version);
extern void softether_set_static_ipv4(softether_client_t client, const char *addr);
extern void softether_set_static_ipv4_netmask(softether_client_t client, const char *addr);
extern void softether_set_static_ipv4_gateway(softether_client_t client, const char *addr);
extern uint32_t softether_get_assigned_dns1(const softether_client_t client);
extern uint32_t softether_get_assigned_dns2(const softether_client_t client);
/*
 * Inner MAC control (zigEther TO-14..TO-16) and the custom-route set (TO-9).
 * The routes are declared in the shipped header as well; a duplicate
 * compatible declaration is legal C and keeps us against an older header.
 */
extern void softether_set_enable_custom_routes(softether_client_t client, bool enabled);
extern void softether_set_ipv4_include(softether_client_t client, const char *routes);
extern void softether_set_ipv4_exclude(softether_client_t client, const char *routes);
extern void softether_set_inner_mac(softether_client_t client, const uint8_t *mac);
extern void softether_get_inner_mac(softether_client_t client, uint8_t *out);

#define TAG "SeJni"

static JavaVM *g_vm = NULL;
static jclass g_cls = NULL;          /* global ref to SeNative */
static jmethodID g_on_log = NULL;
static jmethodID g_on_event = NULL;
static jmethodID g_protect_fd = NULL;

/* ---------------------------------------------------------------- helpers */

static JNIEnv *attach_env(bool *attached) {
    JNIEnv *env = NULL;
    *attached = false;
    if (g_vm == NULL) {
        return NULL;
    }
    jint rc = (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
            return NULL;
        }
        *attached = true;
    } else if (rc != JNI_OK) {
        return NULL;
    }
    return env;
}

static void call_static_void(jmethodID mid, jint a, jstring s) {
    if (g_cls == NULL || mid == NULL) {
        return;
    }
    bool attached = false;
    JNIEnv *env = attach_env(&attached);
    if (env == NULL) {
        return;
    }
    (*env)->CallStaticVoidMethod(env, g_cls, mid, a, s);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
    if (attached) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
}

/* ------------------------------------------------------------- callbacks */

/**
 * libsoftether calls this right after it dialled the server socket, before the
 * TLS handshake. On Android the socket must be exempted from the tunnel
 * routing (VpnService.protect) or the handshake loops into our own tun.
 * Returns the fd on success, -1 to make the library abort the connection.
 */
static int android_protect_cb(int fd) {
    if (g_cls == NULL || g_protect_fd == NULL) {
        return fd;
    }
    bool attached = false;
    JNIEnv *env = attach_env(&attached);
    if (env == NULL) {
        return fd;
    }
    jint rc = (*env)->CallStaticIntMethod(env, g_cls, g_protect_fd, (jint)fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        rc = -1;
    }
    if (attached) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
    return rc < 0 ? -1 : fd;
}

static void log_cb(int level, const char *msg) {
    if (msg == NULL) {
        return;
    }
    bool attached = false;
    JNIEnv *env = attach_env(&attached);
    if (env != NULL && g_cls != NULL && g_on_log != NULL) {
        jstring s = (*env)->NewStringUTF(env, msg);
        if (s != NULL) {
            (*env)->CallStaticVoidMethod(env, g_cls, g_on_log, (jint)level, s);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
            }
            (*env)->DeleteLocalRef(env, s);
        }
        if (attached) {
            (*g_vm)->DetachCurrentThread(g_vm);
        }
    }
    /* Ownership rule from softether.h: always release the text. */
    softether_free_log_text(msg);
}

static void event_cb(int event_type, int new_state, void *user_data) {
    (void)user_data;
    if (g_cls == NULL || g_on_event == NULL) {
        return;
    }
    bool attached = false;
    JNIEnv *env = attach_env(&attached);
    if (env == NULL) {
        return;
    }
    (*env)->CallStaticVoidMethod(env, g_cls, g_on_event, (jint)event_type, (jint)new_state);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
    if (attached) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
}

/* ------------------------------------------------------------------ jni */

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_init(JNIEnv *env, jclass cls) {
    if (g_cls != NULL) {
        (*env)->DeleteGlobalRef(env, g_cls);
    }
    g_cls = (jclass)(*env)->NewGlobalRef(env, cls);
    g_on_log = (*env)->GetStaticMethodID(env, cls, "onLog", "(ILjava/lang/String;)V");
    g_on_event = (*env)->GetStaticMethodID(env, cls, "onEvent", "(II)V");
    g_protect_fd = (*env)->GetStaticMethodID(env, cls, "protectFd", "(I)I");
    softether_set_log_callback(log_cb);
    softether_set_android_protect(android_protect_cb);
}

JNIEXPORT jstring JNICALL
Java_io_github_dimasm61_zigether_SeNative_version(JNIEnv *env, jclass cls) {
    (void)cls;
    const char *v = softether_version();
    return (*env)->NewStringUTF(env, v != NULL ? v : "unknown");
}

JNIEXPORT jlong JNICALL
Java_io_github_dimasm61_zigether_SeNative_create(
        JNIEnv *env, jclass cls, jstring server, jint port, jstring hub,
        jstring user, jstring pass) {
    (void)cls;
    const char *c_server = (*env)->GetStringUTFChars(env, server, NULL);
    const char *c_hub = (*env)->GetStringUTFChars(env, hub, NULL);
    const char *c_user = (*env)->GetStringUTFChars(env, user, NULL);
    const char *c_pass = (*env)->GetStringUTFChars(env, pass, NULL);

    softether_client_t c = softether_create(c_server, (uint16_t)port, c_hub, c_user, c_pass);

    (*env)->ReleaseStringUTFChars(env, server, c_server);
    (*env)->ReleaseStringUTFChars(env, hub, c_hub);
    (*env)->ReleaseStringUTFChars(env, user, c_user);
    /* wipe the password copy before releasing it */
    memset((void *)c_pass, 0, strlen(c_pass));
    (*env)->ReleaseStringUTFChars(env, pass, c_pass);

    if (c != NULL) {
        softether_set_event_callback(c, event_cb, NULL);
    }
    return (jlong)(intptr_t)c;
}

/*
 * Any auth mode in one call: mode 0 = anonymous, 1 = password, 2 = plain
 * password, 3 = client certificate (certPem/keyPem are PEM bytes, may be NULL).
 * The username is always passed through: SoftEther resolves the hub user by it.
 */
JNIEXPORT jlong JNICALL
Java_io_github_dimasm61_zigether_SeNative_createAuth(
        JNIEnv *env, jclass cls, jstring server, jint port, jstring hub,
        jstring user, jstring pass, jint mode,
        jbyteArray cert, jbyteArray key) {
    (void)cls;
    const char *c_server = (*env)->GetStringUTFChars(env, server, NULL);
    const char *c_hub = (*env)->GetStringUTFChars(env, hub, NULL);
    const char *c_user = user != NULL ? (*env)->GetStringUTFChars(env, user, NULL) : "";
    const char *c_pass = pass != NULL ? (*env)->GetStringUTFChars(env, pass, NULL) : "";

    jbyte *cert_bytes = NULL;
    jbyte *key_bytes = NULL;
    jsize cert_len = 0, key_len = 0;
    if (cert != NULL) {
        cert_len = (*env)->GetArrayLength(env, cert);
        cert_bytes = (*env)->GetByteArrayElements(env, cert, NULL);
    }
    if (key != NULL) {
        key_len = (*env)->GetArrayLength(env, key);
        key_bytes = (*env)->GetByteArrayElements(env, key, NULL);
    }

    softether_client_t c = softether_create_auth(
            c_server, (uint16_t)port, c_hub,
            c_user, c_pass,
            (uint8_t)mode,
            (const uint8_t *)cert_bytes, (uint32_t)cert_len,
            (const uint8_t *)key_bytes, (uint32_t)key_len);

    if (cert_bytes != NULL) {
        (*env)->ReleaseByteArrayElements(env, cert, cert_bytes, JNI_ABORT);
    }
    if (key_bytes != NULL) {
        (*env)->ReleaseByteArrayElements(env, key, key_bytes, JNI_ABORT);
    }
    (*env)->ReleaseStringUTFChars(env, server, c_server);
    (*env)->ReleaseStringUTFChars(env, hub, c_hub);
    if (user != NULL) {
        (*env)->ReleaseStringUTFChars(env, user, c_user);
    }
    if (c_pass != NULL && c_pass[0] != '\0') {
        memset((void *)c_pass, 0, strlen(c_pass));
    }
    if (pass != NULL) {
        (*env)->ReleaseStringUTFChars(env, pass, c_pass);
    }

    if (c != NULL) {
        softether_set_event_callback(c, event_cb, NULL);
    }
    return (jlong)(intptr_t)c;
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_configure(
        JNIEnv *env, jclass cls, jlong h, jint max_conn, jboolean half_duplex,
        jboolean compress, jboolean udp_accel, jboolean reconnect, jint mtu,
        jint connect_timeout_ms) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    softether_set_max_connections(c, (uint8_t)(max_conn < 1 ? 1 : (max_conn > 32 ? 32 : max_conn)));
    softether_set_half_connection(c, half_duplex == JNI_TRUE);
    softether_set_compression(c, compress == JNI_TRUE);
    softether_set_udp_acceleration(c, udp_accel == JNI_TRUE);
    softether_set_reconnect(c, reconnect == JNI_TRUE, 1000000);
    softether_set_mtu(c, (uint16_t)mtu);
    softether_set_connect_timeout(c, (uint32_t)connect_timeout_ms);
    /* Tunnel is configured by the Android VpnService, never by the library. */
    softether_set_default_route(c, false);
    softether_set_accept_pushed_routes(c, false);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_connect(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_ERR_INVALID_ARG;
    }
    return (jint)softether_connect(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_setTunnelFd(JNIEnv *env, jclass cls, jlong h, jint fd) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_ERR_INVALID_ARG;
    }
    softether_set_tunnel_fd(c, fd);
    return 0;
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_replaceTunFd(JNIEnv *env, jclass cls, jlong h, jint fd) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_ERR_INVALID_ARG;
    }
    return (jint)softether_replace_tun_fd(c, fd);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_runDataLoop(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_ERR_INVALID_ARG;
    }
    return (jint)softether_run_data_loop(c);
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_requestStop(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    softether_request_stop(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getState(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_STATE_DISCONNECTED;
    }
    return (jint)softether_get_state(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getAssignedIp(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    return c == NULL ? 0 : (jint)softether_get_assigned_ip(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getGatewayIp(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    return c == NULL ? 0 : (jint)softether_get_gateway_ip(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getAssignedMask(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    return c == NULL ? 0 : (jint)softether_get_assigned_mask(c);
}

JNIEXPORT jlongArray JNICALL
Java_io_github_dimasm61_zigether_SeNative_getStats(JNIEnv *env, jclass cls, jlong h) {
    (void)cls;
    jlong tmp[6] = {0, 0, 0, 0, 0, 0};
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c != NULL) {
        softether_stats_t st;
        memset(&st, 0, sizeof(st));
        if (softether_get_stats(c, &st) == 0) {
            tmp[0] = (jlong)st.bytes_sent;
            tmp[1] = (jlong)st.bytes_received;
            tmp[2] = (jlong)st.packets_sent;
            tmp[3] = (jlong)st.packets_received;
            tmp[4] = (jlong)st.connect_time_ms;
            tmp[5] = (jlong)st.reconnect_count;
        }
    }
    jlongArray out = (*env)->NewLongArray(env, 6);
    if (out != NULL) {
        (*env)->SetLongArrayRegion(env, out, 0, 6, tmp);
    }
    return out;
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_disconnect(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return SOFTETHER_ERR_INVALID_ARG;
    }
    softether_request_stop(c);
    return (jint)softether_disconnect(c);
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_destroy(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    /* Do NOT clear the event callback here: softether_destroy joins the
     * engine's data-loop thread before freeing the callback context, and the
     * thread's final events still travel through it. Clearing early was a
     * use-after-free window (SIGSEGV in the library thread on disconnect). */
    softether_destroy(c);
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setClientIdentity(
        JNIEnv *env, jclass cls, jstring hostname, jstring os_name, jstring os_version) {
    (void)cls;
    const char *h = hostname != NULL ? (*env)->GetStringUTFChars(env, hostname, NULL) : NULL;
    const char *n = os_name != NULL ? (*env)->GetStringUTFChars(env, os_name, NULL) : NULL;
    const char *v = os_version != NULL ? (*env)->GetStringUTFChars(env, os_version, NULL) : NULL;
    softether_set_client_identity(h, n, v);
    if (h != NULL) (*env)->ReleaseStringUTFChars(env, hostname, h);
    if (n != NULL) (*env)->ReleaseStringUTFChars(env, os_name, n);
    if (v != NULL) (*env)->ReleaseStringUTFChars(env, os_version, v);
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setVerbose(JNIEnv *env, jclass cls, jlong h, jboolean on) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c != NULL) {
        softether_set_verbose(c, on == JNI_TRUE);
    }
}

/* T1: the name the user typed (not the resolved IP) for SNI, the Host header
 * and - in engines from 0.3.16 - the certificate identity check. The symbol
 * exists since 0.3.13, so no weak binding is needed here. */
JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setServerHostname(
        JNIEnv *env, jclass cls, jlong h, jstring host) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    const char *s = host != NULL ? (*env)->GetStringUTFChars(env, host, NULL) : NULL;
    softether_set_hostname(c, s != NULL ? s : "");
    if (s != NULL) (*env)->ReleaseStringUTFChars(env, host, s);
}

/* Trust anchors and certificate pinning only exist in engine releases from
 * 0.3.16. Weak declarations keep libsejni.so loadable against an older
 * libsoftether.so (the pointer is NULL, the call is skipped) instead of
 * failing to resolve at dlopen time and taking the whole library with it. */
__attribute__((weak)) void softether_set_ca_pem(softether_client_t client, const char *pem);
__attribute__((weak)) void softether_set_pinned_cert(softether_client_t client, const char *sha256_hex);

JNIEXPORT jboolean JNICALL
Java_io_github_dimasm61_zigether_SeNative_setCaPem(
        JNIEnv *env, jclass cls, jlong h, jstring pem) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL || softether_set_ca_pem == NULL) {
        return JNI_FALSE;
    }
    const char *s = pem != NULL ? (*env)->GetStringUTFChars(env, pem, NULL) : NULL;
    softether_set_ca_pem(c, s != NULL ? s : "");
    if (s != NULL) (*env)->ReleaseStringUTFChars(env, pem, s);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_dimasm61_zigether_SeNative_setPinnedCert(
        JNIEnv *env, jclass cls, jlong h, jstring hex) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL || softether_set_pinned_cert == NULL) {
        return JNI_FALSE;
    }
    const char *s = hex != NULL ? (*env)->GetStringUTFChars(env, hex, NULL) : NULL;
    softether_set_pinned_cert(c, s != NULL ? s : "");
    if (s != NULL) (*env)->ReleaseStringUTFChars(env, hex, s);
    return JNI_TRUE;
}

/* A checked entry point: success means the engine installed the requested
 * identity and anchor, not merely that the setter symbol exists. */
__attribute__((weak)) bool softether_configure_strict_trust(softether_client_t, const char *, const char *, const char *);

JNIEXPORT jboolean JNICALL
Java_io_github_dimasm61_zigether_SeNative_hasStrictTrust(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return softether_configure_strict_trust != NULL;
}

JNIEXPORT jboolean JNICALL
Java_io_github_dimasm61_zigether_SeNative_configureStrictTrust(JNIEnv *env, jclass cls,
        jlong h, jstring host, jstring ca, jstring pin) {
    (void)cls;
    if (!softether_configure_strict_trust || !h || !host || !ca || !pin) return JNI_FALSE;
    const char *name = (*env)->GetStringUTFChars(env, host, NULL);
    const char *pem = name ? (*env)->GetStringUTFChars(env, ca, NULL) : NULL;
    const char *hex = pem ? (*env)->GetStringUTFChars(env, pin, NULL) : NULL;
    jboolean ok = hex && softether_configure_strict_trust((softether_client_t)(intptr_t)h, name, pem, hex);
    if (hex) (*env)->ReleaseStringUTFChars(env, pin, hex);
    if (pem) (*env)->ReleaseStringUTFChars(env, ca, pem);
    if (name) (*env)->ReleaseStringUTFChars(env, host, name);
    return ok;
}

/* T1: server certificate verification. The engine gained this FFI in 0.3.13,
 * so the symbol is present in every published .so; the positive branch only
 * starts doing something in 0.3.16 (see SeNative.supportsTlsTrust). */
JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setVerifyCertificate(
        JNIEnv *env, jclass cls, jlong h, jboolean on) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c != NULL) {
        softether_set_verify_certificate(c, on == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setStaticIpv4(
        JNIEnv *env, jclass cls, jlong h, jstring ip, jstring netmask, jstring gateway) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    const char *s_ip = ip != NULL ? (*env)->GetStringUTFChars(env, ip, NULL) : NULL;
    const char *s_mask = netmask != NULL ? (*env)->GetStringUTFChars(env, netmask, NULL) : NULL;
    const char *s_gw = gateway != NULL ? (*env)->GetStringUTFChars(env, gateway, NULL) : NULL;

    softether_set_static_ipv4(c, s_ip != NULL ? s_ip : "");
    softether_set_static_ipv4_netmask(c, s_mask != NULL ? s_mask : "");
    softether_set_static_ipv4_gateway(c, s_gw != NULL ? s_gw : "");

    if (s_ip != NULL) {
        (*env)->ReleaseStringUTFChars(env, ip, s_ip);
    }
    if (s_mask != NULL) {
        (*env)->ReleaseStringUTFChars(env, netmask, s_mask);
    }
    if (s_gw != NULL) {
        (*env)->ReleaseStringUTFChars(env, gateway, s_gw);
    }
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getAssignedDns1(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    return c == NULL ? 0 : (jint)softether_get_assigned_dns1(c);
}

JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_getAssignedDns2(JNIEnv *env, jclass cls, jlong h) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    return c == NULL ? 0 : (jint)softether_get_assigned_dns2(c);
}

/* -------------------------------------------- custom routes / inner MAC ---- */

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setEnableCustomRoutes(
        JNIEnv *env, jclass cls, jlong h, jboolean on) {
    (void)env;
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c != NULL) {
        softether_set_enable_custom_routes(c, on == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setIpv4Include(
        JNIEnv *env, jclass cls, jlong h, jstring routes) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    const char *s = routes != NULL ? (*env)->GetStringUTFChars(env, routes, NULL) : NULL;
    softether_set_ipv4_include(c, s != NULL ? s : "");
    if (s != NULL) {
        (*env)->ReleaseStringUTFChars(env, routes, s);
    }
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setIpv4Exclude(
        JNIEnv *env, jclass cls, jlong h, jstring routes) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    const char *s = routes != NULL ? (*env)->GetStringUTFChars(env, routes, NULL) : NULL;
    softether_set_ipv4_exclude(c, s != NULL ? s : "");
    if (s != NULL) {
        (*env)->ReleaseStringUTFChars(env, routes, s);
    }
}

JNIEXPORT void JNICALL
Java_io_github_dimasm61_zigether_SeNative_setInnerMac(
        JNIEnv *env, jclass cls, jlong h, jbyteArray mac) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    if (c == NULL) {
        return;
    }
    if (mac == NULL) {
        // NULL = let the engine randomize again
        softether_set_inner_mac(c, NULL);
        return;
    }
    jsize len = (*env)->GetArrayLength(env, mac);
    if (len < 6) {
        return;
    }
    jbyte *b = (*env)->GetByteArrayElements(env, mac, NULL);
    if (b != NULL) {
        softether_set_inner_mac(c, (const uint8_t *) b);
        (*env)->ReleaseByteArrayElements(env, mac, b, JNI_ABORT);
    }
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_dimasm61_zigether_SeNative_getInnerMac(JNIEnv *env, jclass cls, jlong h) {
    (void)cls;
    softether_client_t c = (softether_client_t)(intptr_t)h;
    uint8_t mac[6] = {0, 0, 0, 0, 0, 0};
    if (c != NULL) {
        softether_get_inner_mac(c, mac);
    }
    jbyteArray out = (*env)->NewByteArray(env, 6);
    if (out == NULL) {
        return NULL;
    }
    (*env)->SetByteArrayRegion(env, out, 0, 6, (const jbyte *) mac);
    return out;
}

/* --------------------------------------------------------------- ping ---- */

static uint16_t icmp_checksum(const void *data, size_t len) {
    const uint16_t *p = (const uint16_t *)data;
    uint32_t sum = 0;
    while (len > 1) {
        sum += *p++;
        len -= 2;
    }
    if (len == 1) {
        sum += *(const uint8_t *)p;
    }
    while (sum >> 16) {
        sum = (sum & 0xFFFFu) + (sum >> 16);
    }
    return (uint16_t)(~sum);
}

/**
 * ICMP echo through whatever routing the app currently has (i.e. through the
 * VPN after connect, which is what the "check my home services" button needs).
 *
 * Returns the round-trip time in ms (>= 0) or a negative code:
 *   -1 resolution failed, -2 no ICMP socket, -3 send failed,
 *   -4 no reply (timeout)
 */
JNIEXPORT jint JNICALL
Java_io_github_dimasm61_zigether_SeNative_ping(JNIEnv *env, jclass cls, jstring host, jint timeout_ms) {
    (void)cls;
    if (host == NULL) {
        return -1;
    }
    const char *h = (*env)->GetStringUTFChars(env, host, NULL);
    if (h == NULL) {
        return -1;
    }

    struct sockaddr_in sa;
    memset(&sa, 0, sizeof(sa));
    sa.sin_family = AF_INET;
    jint result = -1;

    if (inet_pton(AF_INET, h, &sa.sin_addr) == 1) {
        result = 0;
    } else {
        struct addrinfo hints;
        memset(&hints, 0, sizeof(hints));
        hints.ai_family = AF_INET;
        hints.ai_socktype = SOCK_DGRAM;
        struct addrinfo *res = NULL;
        if (getaddrinfo(h, NULL, &hints, &res) == 0 && res != NULL) {
            memcpy(&sa, res->ai_addr, sizeof(sa));
            freeaddrinfo(res);
            result = 0;
        }
    }
    (*env)->ReleaseStringUTFChars(env, host, h);
    if (result != 0) {
        return -1;
    }

    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_ICMP);
    if (fd < 0) {
        return -2;
    }
    if (timeout_ms < 100) {
        timeout_ms = 100;
    }
    struct timeval tv;
    tv.tv_sec = timeout_ms / 1000;
    tv.tv_usec = (timeout_ms % 1000) * 1000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    uint8_t pkt[32];
    memset(pkt, 0, sizeof(pkt));
    pkt[0] = 8; /* echo request */
    pkt[1] = 0;
    pkt[4] = 0x12; /* id — kernel overwrites it on ping sockets */
    pkt[5] = 0x34;
    pkt[6] = 0x00;
    pkt[7] = 0x01; /* seq */
    for (int i = 8; i < (int)sizeof(pkt); i++) {
        pkt[i] = (uint8_t)i;
    }
    uint16_t csum = icmp_checksum(pkt, sizeof(pkt));
    pkt[2] = (uint8_t)(csum >> 8);
    pkt[3] = (uint8_t)(csum & 0xFF);

    struct timespec t0, t1;
    jint best_ms = -4;
    // Up to 3 echo requests: the first one is often lost while the ARP cache
    // in libsoftether resolves the peer's MAC on the virtual segment.
    int attempts = 3;
    int per_attempt_ms = timeout_ms / attempts;
    if (per_attempt_ms < 400) {
        per_attempt_ms = 400;
    }
    struct timeval atv;
    atv.tv_sec = per_attempt_ms / 1000;
    atv.tv_usec = (per_attempt_ms % 1000) * 1000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &atv, sizeof(atv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &atv, sizeof(atv));

    for (int attempt = 0; attempt < attempts; attempt++) {
        clock_gettime(CLOCK_MONOTONIC, &t0);
        if (sendto(fd, pkt, sizeof(pkt), 0, (struct sockaddr *)&sa, sizeof(sa)) < 0) {
            close(fd);
            return -3;
        }
        uint8_t buf[512];
        ssize_t n = recv(fd, buf, sizeof(buf), 0);
        clock_gettime(CLOCK_MONOTONIC, &t1);
        if (n <= 0) {
            continue;
        }
        /* raw sockets prepend the IP header, ping sockets do not */
        int off = 0;
        if (n >= 20 && (buf[0] >> 4) == 4) {
            off = (buf[0] & 0x0F) * 4;
        }
        if (n - off < 8 || buf[off] != 0) { /* 0 = echo reply */
            continue;
        }
        long ms = (long)(t1.tv_sec - t0.tv_sec) * 1000L + (long)((t1.tv_nsec - t0.tv_nsec) / 1000000L);
        if (ms < 0) {
            ms = 0;
        }
        close(fd);
        return (jint)ms;
    }
    close(fd);
    return best_ms;
}
