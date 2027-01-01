import org.gradle.api.GradleException
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

val withDragonIcon = providers.gradleProperty("reveneraDragonIcon")
    .map { it.toBoolean() }
    .getOrElse(true)
val layoutMode = providers.gradleProperty("reveneraRustLayout").getOrElse("false")

android {
    namespace = "com.github.gwx90.revenera"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "com.github.gwx90.revenera"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 2
        versionName = "0.2.0"
        buildConfigField("boolean", "REVENERA_DRAGON_ICON", withDragonIcon.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        for (edition in listOf("foss", "fcm")) {
            create(edition) {
                dimension = "edition"
                applicationId = "com.github.gwx90.revenera.$edition"
                buildConfigField("String", "REVENERA_EDITION", "\"$edition\"")
            }
        }
    }

    val signingEnv = listOf("REVENERA_KEYSTORE", "REVENERA_STORE_PASSWORD", "REVENERA_KEY_ALIAS", "REVENERA_KEY_PASSWORD")
        .map { providers.environmentVariable(it).orNull }
    val releaseSigning = if (signingEnv.all { it == null }) null else {
        require(signingEnv.none { it.isNullOrBlank() }) { "Incomplete REVENERA release signing environment" }
        val (keystore, storePass, alias, keyPass) = signingEnv.requireNoNulls()
        signingConfigs.create("release") {
            storeFile = rootProject.file(keystore)
            storePassword = storePass
            keyAlias = alias
            keyPassword = keyPass
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
        }
        release {
            signingConfig = releaseSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    sourceSets {
        getByName("androidTest") {
            assets.srcDir(rootProject.file("protocol/home/v1/signed"))
            assets.srcDir(rootProject.file("protocol/source/v1"))
            assets.srcDir(rootProject.file("protocol/reading"))
            assets.srcDir(rootProject.file("protocol/library"))
        }
        getByName("main") {
            val artwork = if (withDragonIcon) "src/dragonIcons" else "src/classicIcons"
            res.directories.add("src/classicIcons/shared")
            res.directories.add("$artwork/res")
            kotlin.directories.add("$artwork/kotlin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Keep the public source in the instrumentation APK only. Use exactly the same
// script as the other clients without including the Rust source directory.
abstract class PublicSourceAsset : DefaultTask() {
    @get:InputFile abstract val script: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction fun copyScript() {
        script.get().asFile.copyTo(assets.file("xkcd.js").get().asFile, overwrite = true)
    }
}

androidComponents.onVariants { variant ->
    variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(
        tasks.register<PublicSourceAsset>("copy${variant.name.replaceFirstChar { it.uppercase() }}PublicSource") {
            script.set(rootProject.layout.projectDirectory.file("ReVenera-Core/src/shelf/xkcd.js"))
        }, PublicSourceAsset::assets,
    )
    if (withDragonIcon) variant.sources.manifests.addStaticManifestFile("src/dragonIcons/AndroidManifest.xml")
}

composeCompiler {
    // Compose group tracing requires an extra artifact. R8 still emits its own mapping.txt.
    includeComposeMappingFile.set(false)
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

val fossForbiddenGroups = setOf(
    "com.google.firebase",
    "com.google.android.gms",
    "com.google.android.play",
    "com.google.mlkit",
    "com.google.android.libraries.places",
)

configurations.configureEach {
    if (!name.contains("Foss", ignoreCase = true)) return@configureEach
    // UnifiedPush publishes a JVM Tink dependency. Use its Android build in every FOSS variant.
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.google.crypto.tink:tink")).using(module(libs.tink.android.get().toString()))
    }
    if (name.endsWith("RuntimeClasspath")) {
        resolutionStrategy.eachDependency {
            val group = requested.group
            if (fossForbiddenGroups.any { group == it || group.startsWith("$it.") }) {
                throw GradleException(
                    "Dependency not allowed in FOSS runtime classpath: ${requested.group}:${requested.name}",
                )
            }
        }
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:network"))
    implementation(project(":core:jsengine"))
    implementation(project(":core:image"))
    implementation(project(":core:storage"))
    implementation(project(":feature:follow"))
    implementation(project(":feature:home"))
    implementation(project(":feature:explore"))
    implementation(project(":feature:search"))
    implementation(project(":feature:details"))
    implementation(project(":feature:favorites"))
    implementation(project(":feature:library"))
    implementation(project(":feature:reader"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:sources"))

    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    implementation(libs.zxing.core)
    "fossImplementation"(libs.unifiedpush.connector)
    "fcmImplementation"(libs.firebase.messaging)
    "fcmImplementation"(libs.firebase.installations)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.navigation.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
    // Robolectric needs the host JNA dispatcher, separate from the Android AAR.
    if (layoutMode == "true") testRuntimeOnly(libs.jna)
    if (layoutMode == "shadow") add("testDebugRuntimeOnly", libs.jna)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

tasks.withType<Test>().configureEach {
    val weekly = rootProject.file("protocol/home/v1/signed/weekly-ranking-1.2.0.rvp")
    inputs.file(weekly)
    systemProperty("home.package.weekly", weekly.absolutePath)
    systemProperty("reveneraDragonIcon", withDragonIcon.toString())
    if (layoutMode == "true" || (layoutMode == "shadow" && name.contains("Debug"))) {
        systemProperty("jna.library.path", rootProject.file("core/rustbridge/build/generated/uniffi/host").absolutePath)
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}
