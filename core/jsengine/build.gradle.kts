import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.github.gwx90.revenera.core.jsengine"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()

        consumerProguardFiles("consumer-rules.pro")
        ndk.abiFilters += setOf("arm64-v8a", "x86_64")
    }

    ndkVersion = libs.versions.ndk.get()

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
val cmake = sdk.resolve("cmake/3.22.1/bin/cmake")
val hostBuild = layout.buildDirectory.dir("host/quickjs").get().asFile
val javaHome = providers.environmentVariable("JAVA_HOME").orElse(System.getProperty("java.home"))
val ndkPrebuilt = sdk.resolve("ndk/${libs.versions.ndk.get()}/toolchains/llvm/prebuilt")
val nativeSources = file("src/main/cpp")

val configureHostQuickJsJni = tasks.register<Exec>("configureHostQuickJsJni") {
    inputs.file(nativeSources.resolve("CMakeLists.txt"))
    inputs.property("javaHome", javaHome)
    inputs.property("ndkPrebuilt", ndkPrebuilt.absolutePath)
    outputs.file(hostBuild.resolve("CMakeCache.txt"))
    commandLine(
        cmake, "-S", nativeSources, "-B", hostBuild, "-DREVENERA_HOST=ON",
        "-DJAVA_HOME_OVERRIDE=${javaHome.get()}", "-DNDK_PREBUILT=$ndkPrebuilt",
        "-DCMAKE_BUILD_TYPE=Debug",
    )
}

val compileHostQuickJsJni = tasks.register<Exec>("compileHostQuickJsJni") {
    dependsOn(configureHostQuickJsJni)
    inputs.dir(nativeSources)
    inputs.file(hostBuild.resolve("CMakeCache.txt"))
    outputs.file(hostBuild.resolve(System.mapLibraryName("revenera_qjs")))
    commandLine(cmake, "--build", hostBuild, "--parallel")
}

tasks.withType<Test>().configureEach {
    dependsOn(compileHostQuickJsJni)
    val fixture = rootProject.file("protocol/source/v1")
    inputs.dir(fixture)
    systemProperty("source.fixture", fixture.absolutePath)
    systemProperty("java.library.path", hostBuild.absolutePath)
    // Both Robolectric and the real host JNI library load native code during these tests.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    api(project(":core:network"))
    implementation(project(":core:datastore"))
    implementation(project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    testImplementation(project(":core:database"))

    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.testing)
}
