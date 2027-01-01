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
    implementation(project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")

    // PageJumpTarget attributes and image favorite extras carry arbitrary JSON
    // returned by JS sources; the model exposes it as JsonElement without any
    // Android dependency.
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    val cases = rootProject.file("protocol/rules/v1/cases.json")
    inputs.file(cases)
    systemProperty("content.rules.cases", cases.absolutePath)
}
