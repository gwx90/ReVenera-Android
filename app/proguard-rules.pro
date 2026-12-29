# Manifest components and JNI entry points are covered by AAPT and module consumer rules.
# Keep stable route names across navigation state restoration. Serializers supply their own rules.
-keepnames,allowoptimization @kotlinx.serialization.Serializable class com.github.gwx90.revenera.*Route

# Coil discovers this factory through META-INF/services, including in the FOSS build.
-keep,allowoptimization class coil3.network.okhttp.internal.OkHttpNetworkFetcherServiceLoaderTarget {
    public <init>();
}

# CameraX Compose 1.7.0 pulls in Guava 33.2.1-android's CLASS-retained J2ObjC field annotation.
-dontwarn com.google.j2objc.annotations.RetainedWith
