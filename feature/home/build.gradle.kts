plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

val layoutMode = providers.gradleProperty("reveneraRustLayout").getOrElse("false")
require(layoutMode in setOf("false", "shadow", "true")) { "reveneraRustLayout must be false, shadow or true" }
val compareLayout = layoutMode == "shadow"
val useRustLayout = layoutMode == "true"

android {
    namespace = "com.github.gwx90.revenera.feature.home"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        buildConfigField("boolean", "COMPARE_HOME_LAYOUT", compareLayout.toString())
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // A shadow build must never enable Rust or its dependencies in a release APK.
    for (type in listOf("debug", "release")) {
        val bridge = useRustLayout || (type == "debug" && compareLayout)
        sourceSets.getByName(type).kotlin.directories.add(
            if (bridge) "src/rust/kotlin" else "src/reference/kotlin"
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

// Contract tests drive the real QuickJS-NG engine through its host build.
tasks.withType<Test>().configureEach {
    dependsOn(":core:jsengine:compileHostQuickJsJni")
    systemProperty("java.library.path", rootProject.file("core/jsengine/build/host/quickjs").absolutePath)
    jvmArgs("--enable-native-access=ALL-UNNAMED")

    val cases = rootProject.file("protocol/home/layout-v1-cases.json")
    inputs.file(cases)
    systemProperty("home.layout.cases", cases.absolutePath)
    val samples = rootProject.file("protocol/home/v1/signed")
    inputs.dir(samples)
    systemProperty("home.package.samples", samples.absolutePath)
    val acceptance = rootProject.file("protocol/home/v1/samples")
    inputs.dir(acceptance)
    systemProperty("home.acceptance", acceptance.absolutePath)
    // Robolectric uses separate class loaders for native and legacy graphics. All QuickJS tests in
    // the same JVM must use one mode because the JNI library can only be loaded by one class loader.
    if (providers.gradleProperty("captureHomeScreens").orNull.toBoolean()) {
        systemProperty("robolectric.graphicsMode", "NATIVE")
        val screens = layout.buildDirectory.dir("reports/home-acceptance/$name")
        outputs.dir(screens)
        systemProperty("home.acceptance.screens", screens.get().asFile.absolutePath)
    }
    if (useRustLayout || (compareLayout && name.contains("Debug"))) {
        systemProperty("home.layout.native", useRustLayout.toString())
        systemProperty("home.layout.shadow", compareLayout.toString())
        systemProperty("jna.library.path", rootProject.file("core/rustbridge/build/generated/uniffi/host").absolutePath)
    }
    // Ordinary Android tests only need the shared cases. Opt in to a live Rust process.
    if (providers.gradleProperty("verifyRustLayout").orNull.toBoolean()) {
        systemProperty("home.layout.rust", rootProject.file("tools/home-layout").absolutePath)
        systemProperty("home.layout.report", layout.buildDirectory.dir("reports/home-layout").get().asFile.absolutePath)
        outputs.upToDateWhen { false }
    }
}

dependencies {
    if (useRustLayout || compareLayout) {
        val scope = if (compareLayout) "debugImplementation" else "implementation"
        add(scope, project(mapOf("path" to ":core:rustbridge", "configuration" to "bridgeAar")))
        add(scope, "net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
        add(if (compareLayout) "testDebugRuntimeOnly" else "testRuntimeOnly", libs.jna)
    }
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:jsengine"))
    implementation(project(":feature:details"))
    implementation(project(":core:image"))
    implementation(libs.coil.compose)
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.core.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.testing)
    testImplementation(project(":core:database"))
}
