plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.github.gwx90.revenera.core.storage"
    compileSdk = libs.versions.compileSdk.get().toInt()

    testOptions { unitTests.isIncludeAndroidResources = true }
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        ndk.abiFilters += setOf("arm64-v8a", "x86_64")
        consumerProguardFiles("consumer-rules.pro")
    }

    ndkVersion = libs.versions.ndk.get()
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
val cmake = sdk.resolve("cmake/3.22.1/bin/cmake")
val ndkPrebuilt = sdk.resolve("ndk/${libs.versions.ndk.get()}/toolchains/llvm/prebuilt")
val nativeSources = file("src/main/cpp")
val host = layout.buildDirectory.dir("host/7z").get().asFile
val hostLibrary = host.resolve(System.mapLibraryName("revenera_7z"))

val configureHostSevenZip by tasks.registering(Exec::class) {
    inputs.file(nativeSources.resolve("CMakeLists.txt"))
    inputs.property("ndkPrebuilt", ndkPrebuilt.absolutePath)
    outputs.file(host.resolve("CMakeCache.txt"))
    commandLine(cmake, "-S", nativeSources, "-B", host, "-DNDK_PREBUILT=$ndkPrebuilt", "-DCMAKE_BUILD_TYPE=Debug")
}

val compileHostSevenZip by tasks.registering(Exec::class) {
    dependsOn(configureHostSevenZip)
    inputs.dir(nativeSources)
    inputs.file(host.resolve("CMakeCache.txt"))
    outputs.file(hostLibrary)
    commandLine(cmake, "--build", host, "--parallel")
}

tasks.withType<Test>().configureEach {
    dependsOn(compileHostSevenZip)
    inputs.file(hostLibrary)
    val chapters = rootProject.file("protocol/reading/chapters.cbz")
    inputs.file(chapters)
    systemProperty("reading.fixture", chapters.absolutePath)
    val portable = rootProject.file("protocol/library/v1/reading.json")
    val multiChapter = rootProject.file("protocol/library/v1/multi-chapter.json")
    inputs.file(multiChapter)
    systemProperty("library.multiChapter", multiChapter.absolutePath)
    inputs.file(portable)
    systemProperty("library.fixture", portable.absolutePath)
    systemProperty("java.io.tmpdir", temporaryDir.absolutePath)
    systemProperty("java.library.path", host.absolutePath)
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

dependencies {
    implementation(project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:network"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.hilt.android)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver3)
}
