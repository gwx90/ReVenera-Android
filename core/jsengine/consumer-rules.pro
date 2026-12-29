-keep class com.github.gwx90.revenera.core.jsengine.QuickJsNative { native <methods>; }
-keepclassmembers class com.github.gwx90.revenera.core.jsengine.QuickJsRuntime {
    java.lang.String onSyncMessage(java.lang.String, long);
    boolean onAsyncMessage(java.lang.String, long, long);
    boolean onNativePromise(long, java.lang.String, java.lang.String);
    boolean isClosing(long);
}
