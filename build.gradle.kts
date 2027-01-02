plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt.android) apply false
}

// The APK uses JNA's Android AAR. JVM and Robolectric callers of shared rules
// load the host dispatcher and the library generated with the same bindings.
val hostJna = libs.jna
subprojects {
    if (path == ":app" || path.startsWith(":feature:") || (path.startsWith(":core:") && path != ":core:rustbridge")) {
        val host = rootProject.file("core/rustbridge/build/generated/uniffi/host")
        pluginManager.withPlugin(if (path == ":app") "com.android.application" else "com.android.library") {
            dependencies.add("testRuntimeOnly", hostJna)
            tasks.withType<Test>().configureEach {
                dependsOn(":core:rustbridge:generateBridge")
                inputs.dir(host)
                systemProperty("jna.library.path", host.absolutePath)
                jvmArgs("--enable-native-access=ALL-UNNAMED")
            }
        }
    }
}

tasks.register("verifyShiftLeft") {
    group = "verification"
    description = "Check production Android sources and build configuration against the migration rules."
    val root = rootDir
    val files = fileTree(root) {
        include("*.gradle*", "gradle.properties", "gradle/**/*.gradle*", "gradle/*.toml")
        for (module in listOf("app", "core/*", "feature/*")) {
            include("$module/*.gradle*", "$module/src/*/**/*.kt", "$module/src/*/**/*.java")
        }
        exclude("**/src/test*/**", "**/src/androidTest*/**", "**/src/androidHostTest*/**")
    }
    inputs.files(files)
    doLast {
        val errors = mutableListOf<String>()
        val tokens = Regex("""(?s)/\*.*?\*/|(?://|#)[^\n]*|"{3}.*?"{3}|"(?:\\.|[^"\\])*+"|'(?:\\.|[^'\\])*'""")
        val buildRules = mapOf(
            "extended icons" to Regex("""material[.-]icons[.-]extended"""),
            "stdlib exclusion" to Regex("""\b(?:exclude|force)\s*(?:\([^)]*|[^\n(]*)kotlin-stdlib"""),
            "metadata bypass" to Regex("""-Xskip[-]metadata-version-check"""),
        )
        val links = Regex("""\b(?:Files\s*\.\s*createLink|Os\s*\.\s*link)\s*\(""")
        val cookies = Regex("""\bsetAcceptCookie\s*\(\s*true\s*\)""")
        val compress = Regex(
            """(?i)\b\w*bitmap\s*\??\.\s*compress\s*\(|\.\s*compress\s*\(\s*""" +
                """(?:(?:android\.graphics\.)?(?:Bitmap\.)?CompressFormat\.|[\w.]+\s*,\s*(?:\d+|[\w.]*quality)\s*,)"""
        )
        val offlineSave = Regex(
            """is\s+ReaderImageHandle\.DecodedBitmap\s*->\s*check\(\s*handle\.bitmap\.compress\(""" +
                """\s*Bitmap\.CompressFormat\.WEBP_LOSSLESS,\s*100,\s*out\s*\)\s*\)"""
        )
        val decode = Regex("""\bBitmapFactory\s*\.\s*decode\w+\s*\(""")
        // Only exempt the call using these specific bounds-only options.
        val flag = """inJustDecodeBounds\s*=\s*true"""
        val options = """BitmapFactory\.Options\(\)\.(?:apply|also)\s*\{\s*(?:it\.)?$flag\s*}"""
        val arguments = decode.pattern + """(?:[^();{}]|\([^()]*\))*?,\s*"""
        val useBlock = """(?:[^;{}=\n]*?\.use\s*\{\s*(?:\w+\s*->\s*)?)?"""
        val bounds = Regex(
            """\b(\w+)\s*(?:=\s*$options|\.\s*$flag)\s*;?\s*$useBlock$arguments\1\s*\)|$arguments$options\s*\)"""
        )
        val sdk = """\b(?:(?:Build\.)?VERSION\.)?SDK_INT\b"""
        val codes = """(?:(?:Build\.)?VERSION_CODES\.)?"""
        val legacy = "BASE|CUPCAKE|DONUT|ECLAIR|FROYO|GINGERBREAD|HONEYCOMB|ICE_CREAM_SANDWICH|" +
            "JELLY_BEAN|KITKAT|LOLLIPOP|M|N|O|P|Q|R|S"
        val old = """(?:[12]?\d|3[0-2]|$codes(?:$legacy)(?:_\w+)?)"""
        val min = """(?:33|${codes}TIRAMISU)"""
        // API 33 itself is still a valid special case (e.g. foreground service instead of UIDT).
        val obsolete = Regex(
            """$sdk\s*(?:[<>!=]=?\s*$old|(?:>=|<(?![=]))\s*$min)\b|""" +
                """\b(?:$old\s*[<>!=]=?|$min\s*(?:<=|>(?![=])))\s*$sdk"""
        )
        val storage = Regex("""^(?:core/storage|feature/(?:library|favorites|follow|settings))/""")
        val factory = """\b(?:\w*InputStream|inputStream|byteStream|bufferedReader|reader|openPage|openCover)\s*\("""
        val streamName = Regex("""\b(\w+)\s*(?:(?:\([^(){}]*\))?\s*:\s*[\w.]*(?:InputStream|Reader)\b|=\s*[^;{}\n]*?$factory)""")
        val functionStart = Regex("""(?=\bfun\b)""")
        val readAll = """[!?\s]*(?:\.\s*read(?:Text|Bytes)\s*\(|::\s*read(?:Text|Bytes)\b)"""
        val streamReference = Regex("""\b(?:\w*InputStream\s*::\s*readBytes|\w*Reader\s*::\s*readText)\b""")
        val useStream = """[!?\s]*\.\s*use\s*\{\s*(?:(\w+)\s*->[^{}]*?\b\1|(?!\s*\w+\s*->)[^{}]*?\bit)"""
        for (file in files) {
            val path = file.relativeTo(root).invariantSeparatorsPath
            val source = file.extension == "kt" || file.extension == "java"
            // Preserve line numbers. Dependency coordinates live in strings, Android calls do not.
            val code = tokens.replace(file.readText()) {
                if (!source && it.value.first() in "\"'") it.value else " " + "\n".repeat(it.value.count { c -> c == '\n' })
            }
            fun report(start: Int, reason: String) {
                errors += "$path:" + (code.take(start).count { it == '\n' } + 1) + ": $reason"
            }
            fun checkCalls(pattern: Regex, reason: String, allowed: (Int) -> Boolean = { false }) {
                for (match in pattern.findAll(code)) {
                    if (!allowed(match.range.first)) report(match.range.first, reason)
                }
            }
            if (!source) {
                for ((reason, pattern) in buildRules) checkCalls(pattern, reason)
                continue
            }
            checkCalls(links, "hard link")
            checkCalls(cookies, "explicit WebView cookie opt-in")
            checkCalls(obsolete, "obsolete SDK branch")
            val offline = if (path == "feature/library/src/main/kotlin/com/github/gwx90/revenera/feature/library/download/DownloadTransfer.kt") {
                offlineSave.find(code)?.range
            } else null
            checkCalls(compress, "bitmap re-encoding") { offline?.contains(it) == true }
            checkCalls(decode, "use ImageDecoder") { start -> bounds.findAll(code).any { start in it.range } }
            if (storage.containsMatchIn(path)) {
                checkCalls(streamReference, "unbounded stream read")
                // A different function may reuse a stream parameter name for a private File.
                var offset = 0
                for (body in code.splitToSequence(functionStart)) {
                    if ("readBytes" in body || "readText" in body) {
                        val names = streamName.findAll(body).map { it.groupValues[1] }.distinct().joinToString("|")
                        val call = """$factory[^;{}\n]*?\)"""
                        val receiver = if (names.isEmpty()) call else """(?:\b(?:$names)\b(?:\([^(){}]*\))?|$call)"""
                        val stream = """$receiver(?:[!?\s]*\.\s*\w+\s*\([^(){}]*\))*"""
                        for (read in Regex("""$stream(?:$useStream)?$readAll""").findAll(body)) {
                            report(offset + read.range.last, "unbounded stream read")
                        }
                    }
                    offset += body.length
                }
            }
        }
        if (errors.isNotEmpty()) throw GradleException(errors.sorted().joinToString("\n"))
        logger.lifecycle("Shift Left: " + files.files.size + " files checked, no violations.")
    }
}
