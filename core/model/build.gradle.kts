plugins {
    alias(libs.plugins.android.library)
}

val useRustRules = providers.gradleProperty("reveneraRustRules").getOrElse("false").toBooleanStrict()

android {
    sourceSets.getByName("main").kotlin.directories.add(
        if (useRustRules) "src/rust/kotlin" else "src/reference/kotlin"
    )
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
    if (useRustRules) {
        implementation(project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
        implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
        testRuntimeOnly(libs.jna)
    }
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
    systemProperty("content.rules.rust", useRustRules.toString())
    if (useRustRules) {
        val host = rootProject.file("core/rustbridge/build/generated/uniffi/host")
        inputs.dir(host)
        systemProperty("jna.library.path", host.absolutePath)
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}
