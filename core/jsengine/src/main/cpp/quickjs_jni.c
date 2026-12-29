#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include "quickjs.h"

#define JNI_FN(name) Java_com_github_gwx90_revenera_core_jsengine_QuickJsNative_##name

typedef struct Callback {
    int64_t id;
    JSValue function;
    struct Callback *next;
} Callback;

// All entry points, including destruction, run on one Java executor thread.
// No JNI local references or borrowed JSValues survive an entry point.
typedef struct {
    JNIEnv *env;
    jobject owner;
    jmethodID sync, async, result, closing;
    JSRuntime *rt;
    JSContext *ctx;
    JSValue finish, complete, invoke, process, finish_image;
    Callback *callbacks;
    int64_t next_id;
    time_t deadline;
} Runtime;

static JSValue from_java(Runtime *r, jstring s) {
    if (!s) return JS_NULL;
    JNIEnv *env = r->env;
    jsize length = (*env)->GetStringLength(env, s);
    const jchar *chars = (*env)->GetStringChars(env, s, NULL);
    if (!chars) return JS_ThrowOutOfMemory(r->ctx);
    JSValue result = JS_NewStringUTF16(r->ctx, chars, (size_t)length);
    (*env)->ReleaseStringChars(env, s, chars);
    return result;
}

static jstring to_java(Runtime *r, JSValueConst value) {
    size_t length;
    const uint16_t *chars = JS_ToCStringLenUTF16(r->ctx, &length, value);
    if (!chars) return NULL;
    jstring result = (*r->env)->NewString(r->env, chars, (jsize)length);
    JS_FreeCStringUTF16(r->ctx, chars);
    return result;
}

static time_t seconds(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return now.tv_sec;
}

static int interrupt(JSContext *ctx, void *opaque) {
    Runtime *r = opaque;
    return seconds() >= r->deadline ||
           (*r->env)->CallBooleanMethod(r->env, r->owner, r->closing,
                                          (jlong)(intptr_t)JS_GetRuntimeOpaque(r->rt));
}

static void drain(Runtime *r) {
    JSContext *job = NULL;
    int status;
    while ((status = JS_ExecutePendingJob(r->rt, &job)) != 0) {
        if (status < 0 && job) JS_FreeValue(job, JS_GetException(job));
    }
}

static JSValue sync_message(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Runtime *r = JS_GetContextOpaque(ctx);
    JNIEnv *env = r->env;
    jstring input = to_java(r, args[0]);
    if (!input) return JS_EXCEPTION;
    jlong call_id = (jlong)(intptr_t)JS_GetRuntimeOpaque(r->rt);
    jstring output = (*env)->CallObjectMethod(env, r->owner, r->sync, input, call_id);
    (*env)->DeleteLocalRef(env, input);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return JS_ThrowInternalError(ctx, "Synchronous bridge failed");
    }
    JSValue result = from_java(r, output);
    (*env)->DeleteLocalRef(env, output);
    return result;
}

static JSValue start_message(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Runtime *r = JS_GetContextOpaque(ctx);
    JNIEnv *env = r->env;
    int64_t token;
    if (JS_ToInt64(ctx, &token, args[0])) return JS_EXCEPTION;
    jstring input = to_java(r, args[1]);
    if (!input) return JS_EXCEPTION;
    jlong call_id = (jlong)(intptr_t)JS_GetRuntimeOpaque(r->rt);
    jboolean accepted = (*env)->CallBooleanMethod(env, r->owner, r->async, input, (jlong)token, call_id);
    (*env)->DeleteLocalRef(env, input);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return JS_ThrowInternalError(ctx, "Asynchronous bridge failed");
    }
    return JS_NewBool(ctx, accepted);
}

static JSValue retain(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Runtime *r = JS_GetContextOpaque(ctx);
    if (!JS_IsFunction(ctx, args[0])) return JS_ThrowTypeError(ctx, "Expected callback");
    Callback *cb = js_malloc(ctx, sizeof(*cb));
    if (!cb) return JS_EXCEPTION;
    cb->function = JS_DupValue(ctx, args[0]);
    cb->id = ++r->next_id;
    cb->next = r->callbacks;
    r->callbacks = cb;
    return JS_NewInt64(ctx, cb->id);
}

static void drop(Runtime *r, int64_t id) {
    Callback **slot = &r->callbacks;
    while (*slot) {
        Callback *cb = *slot;
        if (cb->id == id) {
            *slot = cb->next;
            JS_FreeValue(r->ctx, cb->function);
            js_free(r->ctx, cb);
            return;
        }
        slot = &cb->next;
    }
}

static JSValue release(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    int64_t id;
    if (JS_ToInt64(ctx, &id, args[0])) return JS_EXCEPTION;
    drop(JS_GetContextOpaque(ctx), id);
    return JS_UNDEFINED;
}

static int notify(Runtime *r, jlong token, JSValueConst value, int failed) {
    JNIEnv *env = r->env;
    jstring text = to_java(r, value);
    int converted = text != NULL;
    if (!text) {
        JS_FreeValue(r->ctx, JS_GetException(r->ctx));
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        text = (*env)->NewStringUTF(env, "Cannot convert JS result");
        failed = 1;
        if (!text) return 0;
    }
    jboolean accepted = (*env)->CallBooleanMethod(env, r->owner, r->result, token,
                                                 failed ? NULL : text, failed ? text : NULL);
    (*env)->DeleteLocalRef(env, text);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    return converted && accepted;
}

static JSValue settle(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    int64_t token;
    if (JS_ToInt64(ctx, &token, args[0])) return JS_EXCEPTION;
    return JS_NewBool(ctx, notify(JS_GetContextOpaque(ctx), token, args[1], JS_ToBool(ctx, args[2])));
}

// The bootstrap keeps the native functions private. A JS source cannot settle
// unrelated requests or call a callback by guessing its integer handle.
static JSValue evaluate(Runtime *r, jstring source, jstring name) {
    JSContext *ctx = r->ctx;
    JSValue script = from_java(r, source);
    JSValue file = from_java(r, name);
    size_t length;
    const char *code = JS_ToCStringLen(ctx, &length, script);
    const char *filename = name ? JS_ToCString(ctx, file) : NULL;
    JSValue result = code ? JS_Eval(ctx, code, length, filename ? filename : "<bridge>",
                                    JS_EVAL_TYPE_GLOBAL) : JS_EXCEPTION;
    JS_FreeCString(ctx, code);
    JS_FreeCString(ctx, filename);
    JS_FreeValue(ctx, script);
    JS_FreeValue(ctx, file);
    return result;
}

static void finish(Runtime *r, jlong token, JSValue value) {
    JSContext *ctx = r->ctx;
    JSValue result = JS_EXCEPTION;
    if (!JS_IsException(value)) {
        JSValue args[] = { JS_NewInt64(ctx, token), value };
        result = JS_Call(ctx, r->finish, JS_UNDEFINED, 2, args);
        JS_FreeValue(ctx, args[0]);
    }
    JS_FreeValue(ctx, value);
    if (JS_IsException(result)) {
        JSValue error = JS_GetException(ctx);
        notify(r, token, error, 1);
        JS_FreeValue(ctx, error);
    }
    JS_FreeValue(ctx, result);
    JS_SetRuntimeOpaque(r->rt, NULL);
    drain(r);
}

static void destroy(Runtime *r) {
    if (r->ctx) {
        while (r->callbacks) drop(r, r->callbacks->id);
        JS_FreeValue(r->ctx, r->finish);
        JS_FreeValue(r->ctx, r->complete);
        JS_FreeValue(r->ctx, r->invoke);
        JS_FreeValue(r->ctx, r->process);
        JS_FreeValue(r->ctx, r->finish_image);
        JS_FreeContext(r->ctx);
    }
    if (r->rt) JS_FreeRuntime(r->rt);
    (*r->env)->DeleteGlobalRef(r->env, r->owner);
    free(r);
}

JNIEXPORT jlong JNICALL JNI_FN(nativeCreateRuntime)(JNIEnv *env, jobject self, jobject owner,
                                                    jstring bootstrap) {
    Runtime *r = calloc(1, sizeof(*r));
    if (!r) return 0;
    r->env = env;
    r->owner = (*env)->NewGlobalRef(env, owner);
    jclass k = (*env)->GetObjectClass(env, owner);
    r->sync = (*env)->GetMethodID(env, k, "onSyncMessage", "(Ljava/lang/String;J)Ljava/lang/String;");
    r->async = (*env)->GetMethodID(env, k, "onAsyncMessage", "(Ljava/lang/String;JJ)Z");
    r->result = (*env)->GetMethodID(env, k, "onNativePromise", "(JLjava/lang/String;Ljava/lang/String;)Z");
    r->closing = (*env)->GetMethodID(env, k, "isClosing", "(J)Z");
    (*env)->DeleteLocalRef(env, k);
    r->finish = r->complete = r->invoke = r->process = r->finish_image = JS_UNDEFINED;
    if (!r->owner || (*env)->ExceptionCheck(env) || !(r->rt = JS_NewRuntime())) goto failure;
#ifdef REVENERA_HOST_CHECKS
    JS_SetDumpFlags(r->rt, JS_DUMP_LEAKS | JS_DUMP_ATOM_LEAKS | JS_ABORT_ON_LEAKS);
#endif
    JS_SetMemoryLimit(r->rt, 128u * 1024 * 1024);
    JS_SetMaxStackSize(r->rt, 512u * 1024);
    r->ctx = JS_NewContext(r->rt);
    if (!r->ctx) goto failure;
    JSContext *ctx = r->ctx;
    JS_SetContextOpaque(ctx, r);
    r->deadline = seconds() + 30;
    JS_SetInterruptHandler(r->rt, interrupt, r);
    JSValue factory = evaluate(r, bootstrap, NULL);
    if (JS_IsException(factory)) goto failure;
    JSValue args[] = {
        JS_NewCFunction(ctx, sync_message, "sync", 1),
        JS_NewCFunction(ctx, start_message, "start", 2),
        JS_NewCFunction(ctx, retain, "retain", 1),
        JS_NewCFunction(ctx, release, "release", 1),
        JS_NewCFunction(ctx, settle, "settle", 3)
    };
    JSValue api = JS_Call(ctx, factory, JS_UNDEFINED, 5, args);
    for (int i = 0; i < 5; i++) JS_FreeValue(ctx, args[i]);
    JS_FreeValue(ctx, factory);
    if (JS_IsException(api)) goto failure;
    r->finish = JS_GetPropertyUint32(ctx, api, 0);
    r->complete = JS_GetPropertyUint32(ctx, api, 1);
    r->invoke = JS_GetPropertyUint32(ctx, api, 2);
    r->process = JS_GetPropertyUint32(ctx, api, 3);
    r->finish_image = JS_GetPropertyUint32(ctx, api, 4);
    JS_FreeValue(ctx, api);
    if (!JS_IsFunction(ctx, r->finish) || !JS_IsFunction(ctx, r->complete) ||
        !JS_IsFunction(ctx, r->invoke) || !JS_IsFunction(ctx, r->process) ||
        !JS_IsFunction(ctx, r->finish_image)) goto failure;
    return (jlong)(intptr_t)r;
failure:
    destroy(r);
    return 0;
}

JNIEXPORT void JNICALL JNI_FN(nativeEval)(JNIEnv *env, jobject self, jlong handle, jlong token,
                                         jstring source, jstring name) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    r->deadline = seconds() + 30;
    JS_SetRuntimeOpaque(r->rt, (void *)(intptr_t)token);
    finish(r, token, evaluate(r, source, name));
}

JNIEXPORT void JNICALL JNI_FN(nativeProcessImage)(JNIEnv *env, jobject self, jlong handle,
                                                  jlong token, jstring runner, jbyteArray input, jint limit) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    JSContext *ctx = r->ctx;
    r->deadline = seconds() + 30;
    JS_SetRuntimeOpaque(r->rt, (void *)(intptr_t)token);
    jsize len = (*env)->GetArrayLength(env, input);
    if (len < 1 || len > limit) {
        finish(r, token, JS_ThrowRangeError(ctx, "Invalid processImage input size"));
        return;
    }
    JSValue args[] = { evaluate(r, runner, NULL), JS_UNDEFINED, JS_NewInt32(ctx, limit) };
    JSValue result = JS_EXCEPTION;
    if (!JS_IsException(args[0])) {
        // Fill a VM-owned buffer directly. Nothing is pinned across a script call or await.
        args[1] = JS_NewArrayBufferCopy(ctx, NULL, (size_t)len);
        if (!JS_IsException(args[1])) {
            size_t size;
            uint8_t *data = JS_GetArrayBuffer(ctx, &size, args[1]);
            (*env)->GetByteArrayRegion(env, input, 0, len, (jbyte *)data);
            result = JS_Call(ctx, r->process, JS_UNDEFINED, 3, args);
        }
    }
    for (int i = 0; i < 3; i++) JS_FreeValue(ctx, args[i]);
    finish(r, token, result);
}

JNIEXPORT jbyteArray JNICALL JNI_FN(nativeFinishImage)(JNIEnv *env, jobject self, jlong handle,
                                                      jboolean cancel, jint limit) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    JSContext *ctx = r->ctx;
    r->deadline = seconds() + 1;
    JSValue flag = JS_NewBool(ctx, cancel);
    JSValue result = JS_Call(ctx, r->finish_image, JS_UNDEFINED, 1, &flag);
    jbyteArray bytes = NULL;
    if (JS_IsException(result)) {
        JS_FreeValue(ctx, JS_GetException(ctx));
    } else if (!JS_IsUndefined(result)) {
        size_t len;
        uint8_t *data = JS_GetUint8Array(ctx, &len, result);
        if (!data) JS_FreeValue(ctx, JS_GetException(ctx));
        else if (len && len <= (size_t)limit) {
            bytes = (*env)->NewByteArray(env, (jsize)len);
            if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)len, (const jbyte *)data);
        }
    }
    JS_FreeValue(ctx, result);
    if (cancel) drain(r);
    return bytes;
}

JNIEXPORT void JNICALL JNI_FN(nativeCompletePromise)(JNIEnv *env, jobject self, jlong handle,
                                                    jlong call_id, jlong token, jstring data, jstring error) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    JSContext *ctx = r->ctx;
    r->deadline = seconds() + 30;
    JSValue args[] = { JS_NewInt64(ctx, token), from_java(r, data), from_java(r, error) };
    JS_SetRuntimeOpaque(r->rt, (void *)(intptr_t)call_id);
    JSValue result = JS_Call(ctx, r->complete, JS_UNDEFINED, 3, args);
    JS_SetRuntimeOpaque(r->rt, NULL);
    for (int i = 0; i < 3; i++) JS_FreeValue(ctx, args[i]);
    if (JS_IsException(result)) JS_FreeValue(ctx, JS_GetException(ctx));
    JS_FreeValue(ctx, result);
    drain(r);
}

JNIEXPORT void JNICALL JNI_FN(nativeInvokeCallback)(JNIEnv *env, jobject self, jlong handle,
                                                   jlong token, jlong id, jstring json) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    JSContext *ctx = r->ctx;
    r->deadline = seconds() + 30;
    JS_SetRuntimeOpaque(r->rt, (void *)(intptr_t)token);
    Callback *cb = r->callbacks;
    while (cb && cb->id != id) cb = cb->next;
    if (!cb) {
        finish(r, token, JS_ThrowReferenceError(ctx, "Callback handle is closed"));
        return;
    }
    JSValue args[] = { JS_DupValue(ctx, cb->function), from_java(r, json) };
    JSValue result = JS_Call(ctx, r->invoke, JS_UNDEFINED, 2, args);
    JS_FreeValue(ctx, args[0]);
    JS_FreeValue(ctx, args[1]);
    finish(r, token, result);
}

JNIEXPORT void JNICALL JNI_FN(nativeReleaseCallback)(JNIEnv *env, jobject self, jlong handle, jlong id) {
    drop((Runtime *)(intptr_t)handle, id);
}

JNIEXPORT jint JNICALL JNI_FN(nativeCallbackCount)(JNIEnv *env, jobject self, jlong handle) {
    Runtime *r = (Runtime *)(intptr_t)handle;
    jint count = 0;
    for (Callback *cb = r->callbacks; cb; cb = cb->next) count++;
    return count;
}

JNIEXPORT void JNICALL JNI_FN(nativeDestroyRuntime)(JNIEnv *env, jobject self, jlong handle) {
    destroy((Runtime *)(intptr_t)handle);
}
