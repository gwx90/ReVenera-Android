// Keep JSValue and all QuickJS ownership on one worker. The Rust caller owns
// each call's cancellation token and the temporary bytes returned by exchange.
#include <stdlib.h>
#include "quickjs.h"

typedef int (*Stop)(void *call, int idle);
typedef const char *(*Exchange)(void *call, const char *json, size_t length, size_t *size);

typedef struct {
    JSRuntime *rt;
    JSContext *ctx;
    JSValue dispatch;
    Stop stop;
    Exchange exchange;
    void *call;
} Engine;

static int interrupted(JSContext *ctx, void *opaque) {
    Engine *vm = opaque;
    return vm->call && vm->stop(vm->call, 0);
}

static JSValue exchange(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Engine *vm = JS_GetContextOpaque(ctx);
    if (!vm->call || argc != 1 || !JS_IsString(args[0]))
        return JS_ThrowTypeError(ctx, "Invalid host request");
    size_t length, size = 0;
    const char *json = JS_ToCStringLen(ctx, &length, args[0]);
    if (!json) return JS_EXCEPTION;
    const char *reply = vm->exchange(vm->call, json, length, &size);
    JS_FreeCString(ctx, json);
    return reply ? JS_NewStringLen(ctx, reply, size) : JS_NULL;
}

void rv_source_free(Engine *vm) {
    if (vm->ctx) {
        JS_FreeValue(vm->ctx, vm->dispatch);
        JS_FreeContext(vm->ctx);
    }
    if (vm->rt) JS_FreeRuntime(vm->rt);
    free(vm);
}

// boot is the bundled library and dispatcher only. Scripts, method arguments
// and results are passed as data through JS_Call, never interpolated here.
Engine *rv_source_create(const char *boot, size_t len, Stop stop, Exchange io) {
    Engine *vm = calloc(1, sizeof(*vm));
    if (!vm) return NULL;
    vm->rt = JS_NewRuntime();
    if (!vm->rt) goto failed;
    JS_SetMemoryLimit(vm->rt, 64 * 1024 * 1024);
    JS_SetMaxStackSize(vm->rt, 512 * 1024);
    vm->ctx = JS_NewContext(vm->rt);
    if (!vm->ctx) goto failed;
    vm->stop = stop;
    vm->exchange = io;
    JS_SetContextOpaque(vm->ctx, vm);
    JS_SetInterruptHandler(vm->rt, interrupted, vm);
    vm->dispatch = JS_UNDEFINED;
    JSValue global = JS_GetGlobalObject(vm->ctx);
    int rc = JS_SetPropertyStr(vm->ctx, global, "__sourceExchange",
                               JS_NewCFunction(vm->ctx, exchange, "exchange", 1));
    JS_FreeValue(vm->ctx, global);
    if (rc < 0) goto failed;
    vm->dispatch = JS_Eval(vm->ctx, boot, len, "<source-host>", JS_EVAL_TYPE_GLOBAL);
    if (!JS_IsFunction(vm->ctx, vm->dispatch)) goto failed;
    return vm;

failed:
    rv_source_free(vm);
    return NULL;
}

const char *rv_source_call(Engine *vm, void *call, const char *json, size_t length, size_t *size) {
    JSContext *ctx = vm->ctx;
    const char *output = NULL;
    vm->call = call;
    JSValue arg = JS_NewStringLen(ctx, json, length);
    if (JS_IsException(arg)) goto done;
    JSValue promise = JS_Call(ctx, vm->dispatch, JS_UNDEFINED, 1, &arg);
    JS_FreeValue(ctx, arg);
    if (!JS_IsPromise(promise)) goto release;

    // Let rejected host calls unwind their await chains while cancellation
    // still blocks I/O and interrupts running JS. A self-queuing script can
    // never retain jobs into another operation: the worker drops that VM.
    unsigned cleanup_jobs = 32;
    while (JS_IsJobPending(vm->rt) || JS_PromiseState(ctx, promise) == JS_PROMISE_PENDING) {
        // With no queued job the script is awaiting a host event. Sleep in
        // the cancellable wait instead of spinning or blocking future calls.
        int idle = !JS_IsJobPending(vm->rt);
        if (vm->stop(call, idle)) {
            if (idle || !cleanup_jobs) goto release;
            cleanup_jobs--;
        }
        JSContext *job_ctx;
        if (!idle && JS_ExecutePendingJob(vm->rt, &job_ctx) < 0) goto release;
    }
    if (JS_PromiseState(ctx, promise) == JS_PROMISE_FULFILLED) {
        JSValue result = JS_PromiseResult(ctx, promise);
        if (JS_IsString(result)) output = JS_ToCStringLen(ctx, size, result);
        JS_FreeValue(ctx, result);
    }
release:
    JS_FreeValue(ctx, promise);
done:
    // Never attach a source exception (which might include login data) to
    // another request or return it verbatim to the application.
    if (!output) JS_FreeValue(ctx, JS_GetException(ctx));
    vm->call = NULL;
    return output;
}

void rv_source_release(Engine *vm, const char *value) {
    JS_FreeCString(vm->ctx, value);
}

int rv_source_has_jobs(Engine *vm) {
    return JS_IsJobPending(vm->rt);
}
