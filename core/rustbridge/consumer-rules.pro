# JNA maps UniFFI symbols and struct fields by name at runtime.
-keep class com.github.gwx90.revenera.core.rustbridge.** { *; }
-keep class com.sun.jna.** { *; }

# JNA's desktop window-handle helpers reference AWT. UniFFI never calls these on Android.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
