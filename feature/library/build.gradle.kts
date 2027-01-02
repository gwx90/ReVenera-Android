plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.github.gwx90.revenera.feature.library"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    buildFeatures {
        compose = true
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

tasks.withType<Test>().configureEach {
    dependsOn(":core:jsengine:compileHostQuickJsJni")
    val nativeDir = project(":core:jsengine").layout.buildDirectory.dir("host/quickjs").get().asFile
    inputs.file(nativeDir.resolve(System.mapLibraryName("revenera_qjs")))
    systemProperty("java.library.path", nativeDir.absolutePath)
}

dependencies {
    implementation(project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    implementation(project(":core:jsengine"))
    implementation(project(":core:common"))
    implementation(project(":feature:details"))
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":core:network"))
    implementation(libs.okhttp)
    implementation(project(":core:storage"))
    implementation(libs.androidx.activity.compose)
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:image"))
    implementation(project(":core:designsystem"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    // Base Material icon set only; the extended pack stays out of the build.
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
