plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.github.gwx90.revenera.core.model"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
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

dependencies {
    // PageJumpTarget attributes and image favorite extras carry arbitrary JSON
    // returned by JS sources; the model exposes it as JsonElement without any
    // Android dependency.
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
