plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.github.gwx90.revenera.testing.source"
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
    api(project(":core:database"))
    api(project(":core:datastore"))
    api(project(":core:jsengine"))
    implementation(libs.kotlinx.coroutines.core)
}
