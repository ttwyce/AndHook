/*
 * AndHook JNI shim over frida-core (17.32.x, GLib/GObject API).
 *
 * Design:
 *  - Java/Kotlin calls blocking `*_sync` frida-core functions; all calls are
 *    serialized on the Kotlin side (single "frida" executor).
 *  - frida-core delivers script `message` and session `detached` signals on
 *    its GLib main context, which runs in a dedicated loop thread started by
 *    nativeInit(). Callbacks attach the native thread to the JVM, call static
 *    methods on com.andhook.app.core.frida.FridaNative, and detach again.
 *  - Errors are surfaced via a thread-local message buffer (nativeLastError).
 */

#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <pthread.h>
#include <errno.h>
#include <time.h>

#ifdef __ANDROID__
#include <android/log.h>
#define AH_TAG "AndHookFrida"
#define AH_LOGI(...) __android_log_print(ANDROID_LOG_INFO, AH_TAG, __VA_ARGS__)
#define AH_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, AH_TAG, __VA_ARGS__)
#else
#define AH_LOGI(...) do { fprintf(stdout, "[AndHookFrida] "); fprintf(stdout, __VA_ARGS__); fprintf(stdout, "\n"); } while (0)
#define AH_LOGE(...) do { fprintf(stderr, "[AndHookFrida:E] "); fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#endif

#include "frida-core.h"

#define AH_MAX_DEVICES 32
#define AH_MAX_SESSIONS 128
#define AH_MAX_SCRIPTS 512

static JavaVM *g_vm = NULL;
static jclass g_native_class = NULL;
static jmethodID g_on_message = NULL;  /* (J[B[B)V */
static jmethodID g_on_detached = NULL; /* (JI[B)V */

static FridaDeviceManager *g_manager = NULL;
static gboolean g_inited = FALSE;

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static gint64 g_next_device_id = 1;
static gint64 g_next_session_id = 1;
static gint64 g_next_script_id = 1;

typedef struct {
    gint64 id;
    char *key;
    FridaDevice *device;
} DeviceEntry;

typedef struct {
    gint64 id;
    FridaSession *session;
    gint64 device_id;
    guint pid;
} SessionEntry;

typedef struct {
    gint64 id;
    FridaScript *script;
    gint64 session_id;
} ScriptEntry;

static DeviceEntry g_devices[AH_MAX_DEVICES];
static int g_device_count = 0;
static SessionEntry g_sessions[AH_MAX_SESSIONS];
static int g_session_count = 0;
static ScriptEntry g_scripts[AH_MAX_SCRIPTS];
static int g_script_count = 0;

static __thread char g_last_error[1024];

static void ah_set_error(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_last_error, sizeof(g_last_error), fmt, ap);
    va_end(ap);
}

/*
 * Cancellable timeout guard for blocking frida `*_sync` calls. Without this,
 * frida's default 30s attach timeout stalls the whole watcher / UI queue when
 * a target process is stopping or unresponsive.
 */
typedef struct {
    GCancellable *cancellable;
    pthread_mutex_t lock;
    pthread_cond_t cond;
    gboolean finished;
    guint timeout_sec;
    int refs;
} AhCallTimeout;

static void ah_call_timeout_release(AhCallTimeout *t) {
    gboolean destroy = FALSE;
    pthread_mutex_lock(&t->lock);
    t->refs--;
    if (t->refs <= 0) destroy = TRUE;
    pthread_mutex_unlock(&t->lock);
    if (destroy) {
        pthread_cond_destroy(&t->cond);
        pthread_mutex_destroy(&t->lock);
        free(t);
    }
}

static void *ah_call_timeout_thread(void *data) {
    AhCallTimeout *t = (AhCallTimeout *) data;
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    ts.tv_sec += (time_t) t->timeout_sec;
    pthread_mutex_lock(&t->lock);
    while (!t->finished) {
        int rc = pthread_cond_timedwait(&t->cond, &t->lock, &ts);
        if (rc == ETIMEDOUT) {
            if (!t->finished) g_cancellable_cancel(t->cancellable);
            break;
        }
    }
    pthread_mutex_unlock(&t->lock);
    g_object_unref(t->cancellable);
    ah_call_timeout_release(t);
    return NULL;
}

static AhCallTimeout *ah_call_timeout_start(GCancellable *cancellable, guint timeout_sec) {
    AhCallTimeout *t = (AhCallTimeout *) calloc(1, sizeof(AhCallTimeout));
    if (t == NULL) return NULL;
    t->cancellable = g_object_ref(cancellable);
    t->timeout_sec = timeout_sec;
    t->refs = 2; /* caller + timer thread */
    pthread_mutex_init(&t->lock, NULL);
    pthread_cond_init(&t->cond, NULL);
    pthread_t thread;
    if (pthread_create(&thread, NULL, ah_call_timeout_thread, t) != 0) {
        g_object_unref(t->cancellable);
        pthread_cond_destroy(&t->cond);
        pthread_mutex_destroy(&t->lock);
        free(t);
        return NULL;
    }
    pthread_detach(thread);
    return t;
}

static void ah_call_timeout_stop(AhCallTimeout *t) {
    if (t == NULL) return;
    pthread_mutex_lock(&t->lock);
    t->finished = TRUE;
    pthread_cond_signal(&t->cond);
    pthread_mutex_unlock(&t->lock);
    ah_call_timeout_release(t);
}

/* ------------------------------------------------------------------ */
/* JNI helpers                                                         */
/* ------------------------------------------------------------------ */

static JNIEnv *ah_get_env(int *attached) {
    JNIEnv *env = NULL;
    *attached = 0;
    if (g_vm == NULL) return NULL;
    jint r = (*g_vm)->GetEnv(g_vm, (void **) &env, JNI_VERSION_1_6);
    if (r == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, (void **) &env, NULL) != JNI_OK) return NULL;
        *attached = 1;
    } else if (r != JNI_OK) {
        return NULL;
    }
    return env;
}

static jbyteArray ah_bytes(JNIEnv *env, const void *data, size_t len) {
    jbyteArray arr = (*env)->NewByteArray(env, (jsize) len);
    if (arr != NULL && len > 0 && data != NULL) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize) len, (const jbyte *) data);
    }
    return arr;
}

static char *ah_utf8(JNIEnv *env, jstring s) {
    if (s == NULL) return NULL;
    const char *chars = (*env)->GetStringUTFChars(env, s, NULL);
    if (chars == NULL) return NULL;
    char *copy = strdup(chars);
    (*env)->ReleaseStringUTFChars(env, s, chars);
    return copy;
}

static jstring ah_new_string(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    return (*env)->NewStringUTF(env, s);
}

/* ------------------------------------------------------------------ */
/* JSON helpers                                                        */
/* ------------------------------------------------------------------ */

static void json_escape(GString *out, const char *s) {
    if (s == NULL) {
        g_string_append(out, "null");
        return;
    }
    g_string_append_c(out, '"');
    for (const unsigned char *p = (const unsigned char *) s; *p != '\0'; p++) {
        switch (*p) {
            case '"': g_string_append(out, "\\\""); break;
            case '\\': g_string_append(out, "\\\\"); break;
            case '\n': g_string_append(out, "\\n"); break;
            case '\r': g_string_append(out, "\\r"); break;
            case '\t': g_string_append(out, "\\t"); break;
            default:
                if (*p < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", (unsigned) *p);
                    g_string_append(out, buf);
                } else {
                    g_string_append_c(out, (gchar) *p);
                }
        }
    }
    g_string_append_c(out, '"');
}

/* ------------------------------------------------------------------ */
/* frida callbacks (GLib thread)                                       */
/* ------------------------------------------------------------------ */

static void ah_emit_message(gint64 script_id, const char *message, GBytes *data) {
    int attached = 0;
    JNIEnv *env = ah_get_env(&attached);
    if (env == NULL || g_native_class == NULL || g_on_message == NULL) return;

    jbyteArray jmsg = ah_bytes(env, message != NULL ? message : "{}", message != NULL ? strlen(message) : 2);
    jbyteArray jdata = NULL;
    if (data != NULL) {
        gsize size = 0;
        const guint8 *ptr = (const guint8 *) g_bytes_get_data(data, &size);
        jdata = ah_bytes(env, ptr, size);
    }
    (*env)->CallStaticVoidMethod(env, g_native_class, g_on_message, (jlong) script_id, jmsg, jdata);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (jmsg != NULL) (*env)->DeleteLocalRef(env, jmsg);
    if (jdata != NULL) (*env)->DeleteLocalRef(env, jdata);
    if (attached) (*g_vm)->DetachCurrentThread(g_vm);
}

static void ah_on_script_message(FridaScript *script, const gchar *message, GBytes *data, gpointer user_data) {
    (void) script;
    gint64 script_id = (gint64) (intptr_t) user_data;
    ah_emit_message(script_id, message, data);
}

static void ah_append_crash_parameters(GString *out, FridaCrash *crash) {
    GHashTable *params = crash != NULL ? frida_crash_get_parameters(crash) : NULL;
    if (params == NULL) {
        g_string_append(out, "{}");
        return;
    }
    g_string_append_c(out, '{');
    GHashTableIter iter;
    gpointer key, value;
    g_hash_table_iter_init(&iter, params);
    int first = 1;
    while (g_hash_table_iter_next(&iter, &key, &value)) {
        if (key == NULL) continue;
        if (!first) g_string_append_c(out, ',');
        first = 0;
        json_escape(out, (const char *) key);
        g_string_append_c(out, ':');
        if (value == NULL) {
            g_string_append(out, "null");
        } else {
            gchar *printed = g_variant_print((GVariant *) value, TRUE);
            if (printed == NULL) {
                g_string_append(out, "null");
            } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_STRING)) {
                json_escape(out, g_variant_get_string((GVariant *) value, NULL));
            } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_BOOLEAN)) {
                g_string_append(out, g_variant_get_boolean((GVariant *) value) ? "true" : "false");
            } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_INT64)) {
                char buf[32];
                snprintf(buf, sizeof(buf), "%lld", (long long) g_variant_get_int64((GVariant *) value));
                g_string_append(out, buf);
            } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_UINT64)) {
                char buf[32];
                snprintf(buf, sizeof(buf), "%llu", (unsigned long long) g_variant_get_uint64((GVariant *) value));
                g_string_append(out, buf);
            } else {
                json_escape(out, printed);
            }
            g_free(printed);
        }
    }
    g_string_append_c(out, '}');
}

static void ah_on_session_detached(FridaSession *session, FridaSessionDetachReason reason, FridaCrash *crash, gpointer user_data) {
    (void) session;
    gint64 session_id = (gint64) (intptr_t) user_data;

    const gchar *summary = NULL;
    const gchar *process_name = NULL;
    const gchar *report = NULL;
    guint crash_pid = 0;
    if (crash != NULL) {
        summary = frida_crash_get_summary(crash);
        process_name = frida_crash_get_process_name(crash);
        report = frida_crash_get_report(crash);
        crash_pid = frida_crash_get_pid(crash);
    }

    GString *json = g_string_new("{\"reason\":");
    char num[32];
    snprintf(num, sizeof(num), "%d", (int) reason);
    g_string_append(json, num);
    g_string_append(json, ",\"crash\":");
    json_escape(json, summary != NULL ? summary : "");
    g_string_append(json, ",\"crashPid\":");
    snprintf(num, sizeof(num), "%u", crash_pid);
    g_string_append(json, num);
    g_string_append(json, ",\"crashProcessName\":");
    json_escape(json, process_name != NULL ? process_name : "");
    g_string_append(json, ",\"crashReport\":");
    json_escape(json, report != NULL ? report : "");
    g_string_append(json, ",\"crashParameters\":");
    ah_append_crash_parameters(json, crash);
    g_string_append(json, "}");

    int attached = 0;
    JNIEnv *env = ah_get_env(&attached);
    if (env != NULL && g_native_class != NULL && g_on_detached != NULL) {
        jbyteArray jmsg = ah_bytes(env, json->str, json->len);
        (*env)->CallStaticVoidMethod(env, g_native_class, g_on_detached, (jlong) session_id, (jint) reason, jmsg);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        if (jmsg != NULL) (*env)->DeleteLocalRef(env, jmsg);
        if (attached) (*g_vm)->DetachCurrentThread(g_vm);
    }
    g_string_free(json, TRUE);
}

/* ------------------------------------------------------------------ */
/* Lookup helpers (caller holds g_lock)                                */
/* ------------------------------------------------------------------ */

static DeviceEntry *find_device_locked(gint64 id) {
    for (int i = 0; i < g_device_count; i++) {
        if (g_devices[i].id == id) return &g_devices[i];
    }
    return NULL;
}

static SessionEntry *find_session_locked(gint64 id) {
    for (int i = 0; i < g_session_count; i++) {
        if (g_sessions[i].id == id) return &g_sessions[i];
    }
    return NULL;
}

static ScriptEntry *find_script_locked(gint64 id) {
    for (int i = 0; i < g_script_count; i++) {
        if (g_scripts[i].id == id) return &g_scripts[i];
    }
    return NULL;
}

static void remove_script_locked(int index) {
    if (index < 0 || index >= g_script_count) return;
    for (int i = index; i < g_script_count - 1; i++) g_scripts[i] = g_scripts[i + 1];
    g_script_count--;
}

/* ------------------------------------------------------------------ */
/* JNI exports                                                         */
/* ------------------------------------------------------------------ */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeInit(JNIEnv *env, jclass clazz) {
    pthread_mutex_lock(&g_lock);
    if (!g_inited) {
        frida_init();
        g_manager = frida_device_manager_new();
        g_inited = TRUE;
        g_next_device_id = 1;
        g_next_session_id = 1;
        g_next_script_id = 1;
        /* frida_init() with FRIDA_RUNTIME_OTHER already runs its own main loop
         * thread on frida_get_main_context(). Do not start a second loop here:
         * competing loops can stall script timers and signal delivery (e.g.
         * Java.perform's async bridge setup). */
    }
    (void) clazz;
    if (g_native_class == NULL) {
        jclass cls = (*env)->FindClass(env, "com/andhook/app/core/frida/FridaNative");
        if (cls != NULL) {
            g_native_class = (jclass) (*env)->NewGlobalRef(env, cls);
            (*env)->DeleteLocalRef(env, cls);
            g_on_message = (*env)->GetStaticMethodID(env, g_native_class, "onNativeMessage", "(J[B[B)V");
            if (g_on_message == NULL) {
                AH_LOGE("onNativeMessage method not found");
                (*env)->ExceptionClear(env);
            }
            g_on_detached = (*env)->GetStaticMethodID(env, g_native_class, "onNativeDetached", "(JI[B)V");
            if (g_on_detached == NULL) {
                AH_LOGE("onNativeDetached method not found");
                (*env)->ExceptionClear(env);
            }
        } else {
            AH_LOGE("FridaNative class not found");
            (*env)->ExceptionClear(env);
        }
    }
    const char *version = frida_version_string();
    pthread_mutex_unlock(&g_lock);
    return ah_new_string(env, version != NULL ? version : "unknown");
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void) clazz;
    const char *version = frida_version_string();
    return ah_new_string(env, version != NULL ? version : "unknown");
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeLastError(JNIEnv *env, jclass clazz) {
    (void) clazz;
    return ah_new_string(env, g_last_error);
}

JNIEXPORT jlong JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeAddRemoteDevice(JNIEnv *env, jclass clazz, jstring jaddress) {
    (void) clazz;
    if (!g_inited || g_manager == NULL) {
        ah_set_error("frida not initialized");
        return -1;
    }
    char *address = ah_utf8(env, jaddress);
    if (address == NULL) {
        ah_set_error("address is null");
        return -1;
    }

    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_device_count; i++) {
        if (strcmp(g_devices[i].key, address) == 0) {
            gint64 id = g_devices[i].id;
            pthread_mutex_unlock(&g_lock);
            free(address);
            return id;
        }
    }
    pthread_mutex_unlock(&g_lock);

    GError *error = NULL;
    FridaDevice *device = frida_device_manager_add_remote_device_sync(g_manager, address, NULL, NULL, &error);
    if (device == NULL) {
        ah_set_error("%s", error != NULL ? error->message : "add remote device failed");
        if (error != NULL) g_clear_error(&error);
        free(address);
        return -1;
    }

    pthread_mutex_lock(&g_lock);
    if (g_device_count >= AH_MAX_DEVICES) {
        pthread_mutex_unlock(&g_lock);
        ah_set_error("too many devices");
        g_object_unref(device);
        free(address);
        return -1;
    }
    gint64 id = g_next_device_id++;
    DeviceEntry *entry = &g_devices[g_device_count++];
    entry->id = id;
    entry->key = address;
    entry->device = device;
    pthread_mutex_unlock(&g_lock);
    AH_LOGI("remote device added: %s (id=%lld)", address, (long long) id);
    return id;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeRemoveDevice(JNIEnv *env, jclass clazz, jlong device_id) {
    (void) clazz;
    FridaDevice *device = NULL;
    char *key = NULL;
    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_device_count; i++) {
        if (g_devices[i].id == device_id) {
            device = g_devices[i].device;
            key = g_devices[i].key;
            for (int j = i; j < g_device_count - 1; j++) g_devices[j] = g_devices[j + 1];
            g_device_count--;
            break;
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (device == NULL) return JNI_FALSE;

    if (g_manager != NULL && key != NULL) {
        GError *error = NULL;
        frida_device_manager_remove_remote_device_sync(g_manager, key, NULL, &error);
        if (error != NULL) g_clear_error(&error);
    }
    if (key != NULL) free(key);
    g_object_unref(device);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeEnumerateDevices(JNIEnv *env, jclass clazz) {
    (void) clazz;
    GString *out = g_string_new("[");
    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_device_count; i++) {
        if (i > 0) g_string_append_c(out, ',');
        const gchar *name = frida_device_get_name(g_devices[i].device);
        const gchar *fid = frida_device_get_id(g_devices[i].device);
        g_string_append(out, "{\"deviceId\":");
        char num[32];
        snprintf(num, sizeof(num), "%lld", (long long) g_devices[i].id);
        g_string_append(out, num);
        g_string_append(out, ",\"key\":");
        json_escape(out, g_devices[i].key);
        g_string_append(out, ",\"name\":");
        json_escape(out, name != NULL ? name : "");
        g_string_append(out, ",\"fridaId\":");
        json_escape(out, fid != NULL ? fid : "");
        g_string_append(out, ",\"type\":\"remote\"}");
    }
    pthread_mutex_unlock(&g_lock);
    g_string_append_c(out, ']');
    jstring result = ah_new_string(env, out->str);
    g_string_free(out, TRUE);
    return result;
}

static FridaDevice *ah_device_ref(gint64 device_id) {
    FridaDevice *device = NULL;
    pthread_mutex_lock(&g_lock);
    DeviceEntry *e = find_device_locked(device_id);
    if (e != NULL) device = g_object_ref(e->device);
    pthread_mutex_unlock(&g_lock);
    return device;
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeGetDeviceParameters(JNIEnv *env, jclass clazz, jlong device_id) {
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return NULL;
    }
    GError *error = NULL;
    GHashTable *params = frida_device_query_system_parameters_sync(device, NULL, &error);
    g_object_unref(device);
    if (params == NULL) {
        ah_set_error("%s", error != NULL ? error->message : "query_system_parameters failed");
        if (error != NULL) g_clear_error(&error);
        return NULL;
    }
    GString *out = g_string_new("{");
    GHashTableIter iter;
    gpointer key, value;
    g_hash_table_iter_init(&iter, params);
    int first = 1;
    while (g_hash_table_iter_next(&iter, &key, &value)) {
        gchar *printed = g_variant_print((GVariant *) value, TRUE);
        if (printed == NULL) continue;
        if (!first) g_string_append_c(out, ',');
        first = 0;
        json_escape(out, (const char *) key);
        g_string_append_c(out, ':');
        /* String values are printed with quotes by g_variant_print; store raw strings when possible. */
        if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_STRING)) {
            json_escape(out, g_variant_get_string((GVariant *) value, NULL));
        } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_BOOLEAN)) {
            g_string_append(out, g_variant_get_boolean((GVariant *) value) ? "true" : "false");
        } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_INT64)) {
            char buf[32];
            snprintf(buf, sizeof(buf), "%lld", (long long) g_variant_get_int64((GVariant *) value));
            g_string_append(out, buf);
        } else if (g_variant_is_of_type((GVariant *) value, G_VARIANT_TYPE_UINT64)) {
            char buf[32];
            snprintf(buf, sizeof(buf), "%llu", (unsigned long long) g_variant_get_uint64((GVariant *) value));
            g_string_append(out, buf);
        } else {
            json_escape(out, printed);
        }
        g_free(printed);
    }
    g_hash_table_unref(params);
    g_string_append_c(out, '}');
    jstring result = ah_new_string(env, out->str);
    g_string_free(out, TRUE);
    return result;
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeEnumerateApplications(JNIEnv *env, jclass clazz, jlong device_id) {
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return NULL;
    }
    GError *error = NULL;
    FridaApplicationList *list = frida_device_enumerate_applications_sync(device, NULL, NULL, &error);
    g_object_unref(device);
    if (list == NULL) {
        ah_set_error("%s", error != NULL ? error->message : "enumerate_applications failed");
        if (error != NULL) g_clear_error(&error);
        return NULL;
    }
    GString *out = g_string_new("[");
    gint n = frida_application_list_size(list);
    for (gint i = 0; i < n; i++) {
        FridaApplication *app = frida_application_list_get(list, i);
        if (i > 0) g_string_append_c(out, ',');
        g_string_append(out, "{\"identifier\":");
        json_escape(out, frida_application_get_identifier(app));
        g_string_append(out, ",\"name\":");
        json_escape(out, frida_application_get_name(app));
        char num[32];
        snprintf(num, sizeof(num), "%u", (unsigned) frida_application_get_pid(app));
        g_string_append(out, ",\"pid\":");
        g_string_append(out, num);
        g_string_append_c(out, '}');
        g_object_unref(app);
    }
    g_object_unref(list);
    g_string_append_c(out, ']');
    jstring result = ah_new_string(env, out->str);
    g_string_free(out, TRUE);
    return result;
}

JNIEXPORT jstring JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeEnumerateProcesses(JNIEnv *env, jclass clazz, jlong device_id) {
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return NULL;
    }
    GError *error = NULL;
    FridaProcessList *list = frida_device_enumerate_processes_sync(device, NULL, NULL, &error);
    g_object_unref(device);
    if (list == NULL) {
        ah_set_error("%s", error != NULL ? error->message : "enumerate_processes failed");
        if (error != NULL) g_clear_error(&error);
        return NULL;
    }
    GString *out = g_string_new("[");
    gint n = frida_process_list_size(list);
    for (gint i = 0; i < n; i++) {
        FridaProcess *proc = frida_process_list_get(list, i);
        if (i > 0) g_string_append_c(out, ',');
        char num[32];
        snprintf(num, sizeof(num), "%u", (unsigned) frida_process_get_pid(proc));
        g_string_append(out, "{\"pid\":");
        g_string_append(out, num);
        g_string_append(out, ",\"name\":");
        json_escape(out, frida_process_get_name(proc));
        g_string_append_c(out, '}');
        g_object_unref(proc);
    }
    g_object_unref(list);
    g_string_append_c(out, ']');
    jstring result = ah_new_string(env, out->str);
    g_string_free(out, TRUE);
    return result;
}

JNIEXPORT jlong JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeAttach(JNIEnv *env, jclass clazz, jlong device_id, jint pid) {
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return -1;
    }
    GError *error = NULL;
    GCancellable *cancellable = g_cancellable_new();
    AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 5);
    FridaSession *session = frida_device_attach_sync(device, (guint) pid, NULL, cancellable, &error);
    gboolean timed_out = g_cancellable_is_cancelled(cancellable);
    ah_call_timeout_stop(timeout);
    g_object_unref(cancellable);
    g_object_unref(device);
    if (session == NULL) {
        if (timed_out) {
            if (error != NULL && error->message != NULL && error->message[0] != '\0') {
                ah_set_error("attach timed out after 5s: %s", error->message);
            } else {
                ah_set_error("attach timed out after 5s");
            }
        } else {
            ah_set_error("%s", error != NULL ? error->message : "attach failed");
        }
        if (error != NULL) g_clear_error(&error);
        return -1;
    }
    if (error != NULL) g_clear_error(&error);
    pthread_mutex_lock(&g_lock);
    if (g_session_count >= AH_MAX_SESSIONS) {
        pthread_mutex_unlock(&g_lock);
        ah_set_error("too many sessions");
        g_object_unref(session);
        return -1;
    }
    gint64 id = g_next_session_id++;
    SessionEntry *entry = &g_sessions[g_session_count++];
    entry->id = id;
    entry->session = session;
    entry->device_id = device_id;
    entry->pid = (guint) pid;
    pthread_mutex_unlock(&g_lock);

    g_signal_connect(session, "detached", G_CALLBACK(ah_on_session_detached), (gpointer) (intptr_t) id);
    AH_LOGI("attached pid=%d session=%lld", (int) pid, (long long) id);
    return id;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeSessionIsDetached(JNIEnv *env, jclass clazz, jlong session_id) {
    (void) env;
    (void) clazz;
    pthread_mutex_lock(&g_lock);
    SessionEntry *se = find_session_locked(session_id);
    gboolean detached = TRUE;
    if (se != NULL && se->session != NULL) {
        detached = frida_session_is_detached(se->session) ? TRUE : FALSE;
    }
    pthread_mutex_unlock(&g_lock);
    return detached ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeDetach(JNIEnv *env, jclass clazz, jlong session_id) {
    (void) env;
    (void) clazz;
    FridaSession *session = NULL;
    FridaScript *scripts_to_free[AH_MAX_SCRIPTS];
    int script_free_count = 0;

    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_session_count; i++) {
        if (g_sessions[i].id == session_id) {
            session = g_sessions[i].session;
            for (int j = i; j < g_session_count - 1; j++) g_sessions[j] = g_sessions[j + 1];
            g_session_count--;
            break;
        }
    }
    for (int i = g_script_count - 1; i >= 0; i--) {
        if (g_scripts[i].session_id == session_id) {
            if (script_free_count < AH_MAX_SCRIPTS) scripts_to_free[script_free_count++] = g_scripts[i].script;
            remove_script_locked(i);
        }
    }
    pthread_mutex_unlock(&g_lock);

    if (session == NULL) return JNI_FALSE;

    gboolean already_detached = frida_session_is_detached(session) ? TRUE : FALSE;
    if (!already_detached) {
        GError *error = NULL;
        GCancellable *cancellable = g_cancellable_new();
        AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 3);
        frida_session_detach_sync(session, cancellable, &error);
        ah_call_timeout_stop(timeout);
        g_object_unref(cancellable);
        if (error != NULL) g_clear_error(&error);
    }
    for (int i = 0; i < script_free_count; i++) {
        if (scripts_to_free[i] != NULL) g_object_unref(scripts_to_free[i]);
    }
    g_object_unref(session);
    AH_LOGI("detached session=%lld", (long long) session_id);
    return JNI_TRUE;
}

/* Removes a session and its scripts from the native tables without any blocking
 * frida `*_sync` call. Used before force-stopping a target (relaunch) so a stuck
 * session cannot stall the relaunch for the full MCP timeout. */
JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeDropSession(JNIEnv *env, jclass clazz, jlong session_id) {
    (void) env;
    (void) clazz;
    FridaSession *session = NULL;
    FridaScript *scripts_to_free[AH_MAX_SCRIPTS];
    int script_free_count = 0;

    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_session_count; i++) {
        if (g_sessions[i].id == session_id) {
            session = g_sessions[i].session;
            for (int j = i; j < g_session_count - 1; j++) g_sessions[j] = g_sessions[j + 1];
            g_session_count--;
            break;
        }
    }
    for (int i = g_script_count - 1; i >= 0; i--) {
        if (g_scripts[i].session_id == session_id) {
            if (script_free_count < AH_MAX_SCRIPTS) scripts_to_free[script_free_count++] = g_scripts[i].script;
            remove_script_locked(i);
        }
    }
    pthread_mutex_unlock(&g_lock);

    if (session == NULL) return JNI_FALSE;
    for (int i = 0; i < script_free_count; i++) {
        if (scripts_to_free[i] != NULL) g_object_unref(scripts_to_free[i]);
    }
    g_object_unref(session);
    AH_LOGI("dropped session=%lld (fast)", (long long) session_id);
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeCreateScript(JNIEnv *env, jclass clazz, jlong session_id, jstring jsource, jstring jname) {
    (void) clazz;
    FridaSession *session = NULL;
    gboolean session_detached = TRUE;
    pthread_mutex_lock(&g_lock);
    SessionEntry *se = find_session_locked(session_id);
    if (se != NULL && se->session != NULL) {
        session = g_object_ref(se->session);
        session_detached = frida_session_is_detached(session) ? TRUE : FALSE;
    }
    pthread_mutex_unlock(&g_lock);
    if (session == NULL) {
        ah_set_error("session not found: %lld", (long long) session_id);
        return -1;
    }
    if (session_detached) {
        g_object_unref(session);
        ah_set_error("session is detached");
        return -1;
    }
    char *source = ah_utf8(env, jsource);
    char *name = ah_utf8(env, jname);
    if (source == NULL) {
        ah_set_error("script source is null");
        g_object_unref(session);
        free(name);
        return -1;
    }

    FridaScriptOptions *options = frida_script_options_new();
    frida_script_options_set_name(options, name != NULL ? name : "andhook");

    GError *error = NULL;
    GCancellable *cancellable = g_cancellable_new();
    AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 5);
    FridaScript *script = frida_session_create_script_sync(session, source, options, cancellable, &error);
    gboolean timed_out = g_cancellable_is_cancelled(cancellable);
    ah_call_timeout_stop(timeout);
    g_object_unref(cancellable);
    g_object_unref(session);
    g_object_unref(options);
    free(source);
    free(name);
    if (script == NULL) {
        if (timed_out) {
            ah_set_error("create_script timed out after 5s%s%s",
                         (error != NULL && error->message != NULL && error->message[0] != '\0') ? ": " : "",
                         (error != NULL && error->message != NULL && error->message[0] != '\0') ? error->message : "");
        } else {
            ah_set_error("%s", error != NULL ? error->message : "create_script failed");
        }
        if (error != NULL) g_clear_error(&error);
        return -1;
    }

    pthread_mutex_lock(&g_lock);
    if (g_script_count >= AH_MAX_SCRIPTS) {
        pthread_mutex_unlock(&g_lock);
        ah_set_error("too many scripts");
        g_object_unref(script);
        return -1;
    }
    gint64 id = g_next_script_id++;
    ScriptEntry *entry = &g_scripts[g_script_count++];
    entry->id = id;
    entry->script = script;
    entry->session_id = session_id;
    pthread_mutex_unlock(&g_lock);

    g_signal_connect(script, "message", G_CALLBACK(ah_on_script_message), (gpointer) (intptr_t) id);
    return id;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeLoadScript(JNIEnv *env, jclass clazz, jlong script_id) {
    (void) env;
    (void) clazz;
    FridaScript *script = NULL;
    gboolean session_detached = TRUE;
    pthread_mutex_lock(&g_lock);
    ScriptEntry *e = find_script_locked(script_id);
    if (e != NULL) {
        script = g_object_ref(e->script);
        SessionEntry *se = find_session_locked(e->session_id);
        if (se != NULL && se->session != NULL) {
            session_detached = frida_session_is_detached(se->session) ? TRUE : FALSE;
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (script == NULL) {
        ah_set_error("script not found: %lld", (long long) script_id);
        return JNI_FALSE;
    }
    if (session_detached) {
        g_object_unref(script);
        ah_set_error("session is detached");
        return JNI_FALSE;
    }
    GError *error = NULL;
    GCancellable *cancellable = g_cancellable_new();
    AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 5);
    frida_script_load_sync(script, cancellable, &error);
    gboolean timed_out = g_cancellable_is_cancelled(cancellable);
    ah_call_timeout_stop(timeout);
    g_object_unref(cancellable);
    if (timed_out) {
        ah_set_error("script load timed out after 5s%s%s",
                     (error != NULL && error->message != NULL && error->message[0] != '\0') ? ": " : "",
                     (error != NULL && error->message != NULL && error->message[0] != '\0') ? error->message : "");
        if (error != NULL) g_clear_error(&error);
        g_object_unref(script);
        return JNI_FALSE;
    }
    if (error != NULL) {
        ah_set_error("%s", error->message);
        g_clear_error(&error);
        g_object_unref(script);
        return JNI_FALSE;
    }
    g_object_unref(script);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeUnloadScript(JNIEnv *env, jclass clazz, jlong script_id) {
    (void) env;
    (void) clazz;
    FridaScript *script = NULL;
    gboolean session_detached = TRUE;
    pthread_mutex_lock(&g_lock);
    ScriptEntry *e = find_script_locked(script_id);
    if (e != NULL) {
        script = g_object_ref(e->script);
        SessionEntry *se = find_session_locked(e->session_id);
        if (se != NULL && se->session != NULL) {
            session_detached = frida_session_is_detached(se->session) ? TRUE : FALSE;
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (script == NULL) return JNI_FALSE;
    if (!session_detached) {
        GError *error = NULL;
        GCancellable *cancellable = g_cancellable_new();
        AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 3);
        frida_script_unload_sync(script, cancellable, &error);
        ah_call_timeout_stop(timeout);
        g_object_unref(cancellable);
        if (error != NULL) g_clear_error(&error);
    }
    g_object_unref(script);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeDestroyScript(JNIEnv *env, jclass clazz, jlong script_id) {
    (void) env;
    (void) clazz;
    FridaScript *script = NULL;
    GError *error = NULL;
    gboolean session_detached = TRUE;
    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < g_script_count; i++) {
        if (g_scripts[i].id == script_id) {
            gint64 owner_session_id = g_scripts[i].session_id;
            script = g_object_ref(g_scripts[i].script);
            remove_script_locked(i);
            SessionEntry *se = find_session_locked(owner_session_id);
            if (se != NULL && se->session != NULL) {
                session_detached = frida_session_is_detached(se->session) ? TRUE : FALSE;
            }
            break;
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (script == NULL) return JNI_FALSE;
    if (!session_detached && !frida_script_is_destroyed(script)) {
        GCancellable *cancellable = g_cancellable_new();
        AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 3);
        frida_script_unload_sync(script, cancellable, &error);
        ah_call_timeout_stop(timeout);
        g_object_unref(cancellable);
        if (error != NULL) {
            g_clear_error(&error);
            error = NULL;
        }
    }
    g_object_unref(script); /* extra ref taken above */
    g_object_unref(script); /* reference owned by the script table entry */
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeSpawn(JNIEnv *env, jclass clazz, jlong device_id, jstring jprogram) {
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return 0;
    }
    char *program = ah_utf8(env, jprogram);
    if (program == NULL) {
        g_object_unref(device);
        ah_set_error("program is null");
        return 0;
    }
    GError *error = NULL;
    GCancellable *cancellable = g_cancellable_new();
    AhCallTimeout *timeout = ah_call_timeout_start(cancellable, 10);
    guint pid = frida_device_spawn_sync(device, program, NULL, cancellable, &error);
    gboolean timed_out = g_cancellable_is_cancelled(cancellable);
    ah_call_timeout_stop(timeout);
    g_object_unref(cancellable);
    free(program);
    g_object_unref(device);
    if (pid == 0) {
        if (timed_out) ah_set_error("spawn timed out after 10s");
        else ah_set_error("%s", error != NULL ? error->message : "spawn failed");
        if (error != NULL) g_clear_error(&error);
        return 0;
    }
    if (error != NULL) g_clear_error(&error);
    return (jint) pid;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeResume(JNIEnv *env, jclass clazz, jlong device_id, jint pid) {
    (void) env;
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return JNI_FALSE;
    }
    GError *error = NULL;
    frida_device_resume_sync(device, (guint) pid, NULL, &error);
    g_object_unref(device);
    if (error != NULL) {
        ah_set_error("%s", error->message);
        g_clear_error(&error);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_andhook_app_core_frida_FridaNative_nativeKill(JNIEnv *env, jclass clazz, jlong device_id, jint pid) {
    (void) env;
    (void) clazz;
    FridaDevice *device = ah_device_ref(device_id);
    if (device == NULL) {
        ah_set_error("device not found: %lld", (long long) device_id);
        return JNI_FALSE;
    }
    GError *error = NULL;
    frida_device_kill_sync(device, (guint) pid, NULL, &error);
    g_object_unref(device);
    if (error != NULL) {
        ah_set_error("%s", error->message);
        g_clear_error(&error);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}