package com.github.gwx90.revenera.core.jsengine

internal object QuickJsNative {
    init {
        System.loadLibrary("revenera_qjs")
    }

    external fun nativeCreateRuntime(owner: QuickJsRuntime, bootstrap: String): Long
    external fun nativeEval(handle: Long, token: Long, source: String, filename: String)
    external fun nativeProcessImage(handle: Long, token: Long, runner: String, bytes: ByteArray, limit: Int)
    external fun nativeFinishImage(handle: Long, cancel: Boolean, limit: Int): ByteArray?
    external fun nativeCompletePromise(handle: Long, callId: Long, token: Long, encoded: String?, error: String?)
    external fun nativeInvokeCallback(handle: Long, token: Long, id: Long, argsJson: String)
    external fun nativeReleaseCallback(handle: Long, id: Long)
    external fun nativeCallbackCount(handle: Long): Int
    external fun nativeDestroyRuntime(handle: Long)
}
