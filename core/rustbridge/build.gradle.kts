import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.library)
}

version = libs.versions.reveneraCore.get()
val core = rootProject.file("ReVenera-Core")
val generated = layout.buildDirectory.dir("generated/uniffi").get().asFile
val ndk = androidComponents.sdkComponents.sdkDirectory.get().asFile.resolve("ndk/${libs.versions.ndk.get()}")

val generateBridge = tasks.register<Exec>("generateBridge") {
    inputs.files(core.resolve("Cargo.toml"), core.resolve("Cargo.lock"), core.resolve("uniffi.toml"),
        core.resolve("build.rs"), core.resolve("build_bindings.py"))
    inputs.dir(core.resolve("src"))
    inputs.property("ndkVersion", libs.versions.ndk.get())
    inputs.property("minSdk", libs.versions.minSdk.get())
    inputs.property("coreVersion", project.version.toString())
    outputs.dir(generated)
    commandLine("python3", core.resolve("build_bindings.py"), "--output", generated,
        "--ndk", ndk, "--api", libs.versions.minSdk.get(), "--version", project.version)
}

android {
    namespace = "com.github.gwx90.revenera.core.rustbridge"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    sourceSets.getByName("main") {
        kotlin.directories.add(generated.resolve("kotlin").absolutePath)
        jniLibs.srcDir(generated.resolve("jni"))
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}
tasks.named("preBuild") { dependsOn(generateBridge) }

// The Android client consumes the same AAR that can be inspected and distributed separately.
val bridgeAar = configurations.create("bridgeAar") { isCanBeResolved = false }
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    artifacts.add(bridgeAar.name, variant.artifacts.get(SingleArtifact.AAR)) { type = "aar" }
}

dependencies {
    compileOnly(libs.jna)
    testImplementation(libs.jna)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.serialization.json)
}

tasks.withType<Test>().configureEach {
    val fixtures = core.resolve("tests/bindings.json")
    inputs.file(fixtures)
    inputs.dir(generated.resolve("host"))
    systemProperty("core.binding.cases", fixtures.absolutePath)
    systemProperty("jna.library.path", generated.resolve("host").absolutePath)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
