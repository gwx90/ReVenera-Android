package com.github.gwx90.revenera

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.core.content.FileProvider
import androidx.core.view.allViews
import androidx.test.platform.app.InstrumentationRegistry
import com.github.gwx90.revenera.core.model.FavoriteClickAction
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run via scripts/verify-home-android.sh on an empty emulator. Each phase starts in a new process. */
class HomeAcceptanceTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private val first = "community.weekly"
    private val second = "$first · 第 2 份"
    private val permission = "允许这一份查询所选源的排行"
    private val sample = "weekly-ranking-1.2.0.rvp"

    @Test fun homeAcceptance() {
        val phase = InstrumentationRegistry.getArguments().getString("homePhase")
        assumeTrue(phase != null)
        val intent = Intent(instrument.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val launch = instrument.addMonitor(MainActivity::class.java.name, null, false)
        try {
            instrument.targetContext.startActivity(intent)
            activity = checkNotNull(launch.waitForActivityWithTimeout(240_000)) as MainActivity
        } finally {
            instrument.removeMonitor(launch)
        }
        try {
            // Slow emulators can exceed the initial settings read deadline. Use the visible retry once.
            var retried = false
            await("首页") { nodes ->
                if (!retried && nodes.click("重新读取")) {
                    Log.i("HomeAcceptance", "Retried reading settings")
                    retried = true
                }
                nodes.any { it.matches("设置") }
            }
            when (phase) {
                "install" -> installAndArrange()
                "restart" -> restartAndRecover()
                "offline" -> offlineReading()
                "beforeUpgrade" -> {
                    check(runBlocking { activity.comicSourceManager.initialize() }.isEmpty())
                    tap("本地")
                    tap("导入")
                    tap("单个归档")
                    choose("继续", asset("chapters.cbz"))
                    tap("chapters")
                    expect("第 1 页")
                    checkPosition(1, 1)
                }
                "portableRestore" -> {
                    checkPosition(1, 1)
                    tap("设置")
                    tap("应用")
                    fun review(history: Boolean) {
                        tap("跨平台传输范围")
                        toggle("阅读记录", !history)
                        tap("阅读记录")
                        toggle("阅读记录", history)
                        tap("保存")
                        val others = "收藏与文件夹、本地图片书签、按章下载计划、通用偏好"
                        expect(if (history) "阅读记录、$others" else others)
                        choose("导入跨平台书库", asset("v1/reading.json"))
                        expect("合并跨平台书库？")
                        val count = if (history) 1 else 0
                        await("preview scoped positions") { nodes ->
                            nodes.any { node ->
                                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                                    it.text.contains("匹配本地漫画 $count 本，在线进度 $count 章")
                                }
                            }
                        }
                        checkPosition(1, 1)
                    }
                    review(false)
                    tap("取消")
                    await("close preview") { nodes -> nodes.none { it.matches("合并跨平台书库？") } }
                    review(true)
                    tap("合并")
                    checkPosition(2, 2)
                }
                "afterRollback" -> {
                    checkPosition(1, 1)
                    tap("继续阅读")
                    expect("第 1 页")
                    checkPosition(1, 1)
                }
                "afterRestore" -> {
                    checkPosition(2, 2)
                    expect("第2话 · 2/2")
                    tap("继续阅读")
                    expect("第 2 页")
                    checkPosition(2, 2)
                }
                "publicRead", "publicClear", "publicFavorite", "publicLocal", "publicReconnect" -> publicIssue(phase)
                "hideAll" -> {
                    modules()
                    tap("自定义首页")
                    for (label in listOf("每日推荐", "快捷入口", "继续阅读")) tap("隐藏$label")
                    tap("完成")
                    expect("书库")
                }
                "readHidden" -> readWithHiddenShortcuts()
                else -> error("Unknown test phase")
            }
            instrument.sendStatus(0, Bundle().apply {
                putString("homePassed", "$phase pid=${android.os.Process.myPid()}")
            })
        } finally {
            main { activity.finish() }
        }
    }

    // An empty emulator, a real bundled test source and a new process per phase.
    // Only the initial install bypasses the UI. A share intent opens aggregate search.
    private fun publicIssue(phase: String) {
        val cache = activity.cacheDir.resolve("image_cache")
        fun cached(bytes: ByteArray) = cache.walkTopDown().any { file ->
            file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)
        }
        if (phase == "publicRead" || phase == "publicReconnect") {
            runBlocking {
                val sources = activity.comicSourceManager.initialize()
                val script = instrument.context.assets.open("xkcd.js").bufferedReader().use { it.readText() }
                val source = if (phase == "publicRead") {
                    check(sources.isEmpty())
                    activity.comicSourceManager.install(script, "xkcd.js")
                } else sources.single()
                check(source.key == "xkcd" && source.filePath.readText() == script)
            }
            main {
                activity.startActivity(Intent(activity, MainActivity::class.java)
                    .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "614"))
            }
            expect("展开")
            var retries = 0
            await("xkcd search result") { nodes ->
                if (retries < 2 && nodes.click("重试")) retries++
                nodes.none { it.matches("设置") } && nodes.click("Woodpecker")
            }
            if (phase == "publicRead") {
                await("read from details") { it.click("开始阅读") || it.click("继续阅读 第1话") }
                expect("第 1 页")
                main { activity.onBackPressedDispatcher.onBackPressed() }
                expect("下载")
                await("快速收藏") { nodes ->
                    nodes.any {
                        val hold = it.config.getOrNull(SemanticsActions.OnLongClick)
                        hold?.label == "快速收藏" && hold.action?.invoke() == true
                    }
                }
                toggle("收藏", true)
                tap("下载")
                tap("下载全本")
            } else {
                expect("第1话 · 1/1")
                tap("继续阅读 第1话")
                expect("第 1 页")
            }
        }
        val page = downloadedPage()
        when (phase) {
            "publicRead" -> check(cached(page)) { "Downloaded image differs from online image" }
            "publicClear" -> {
                check(cached(page))
                tap("设置")
                tap("应用")
                tap("清理图片缓存")
                val deadline = SystemClock.elapsedRealtime() + 30_000
                while (cached(page)) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Image cache still contains the issue" }
                    Thread.sleep(200)
                }
            }
            "publicFavorite", "publicLocal" -> {
                check(!cached(page)) { "Expected a cold reader without the online image" }
                if (phase == "publicFavorite") {
                    tap("收藏")
                    expect("Woodpecker")
                    tap("收藏操作")
                    tap("点击行为：查看详情")
                    runBlocking {
                        withTimeout(30_000) {
                            activity.appSettingsStore.settings.first { it.onClickFavorite == FavoriteClickAction.READ }
                        }
                    }
                    await("direct reading") { nodes -> nodes.none { it.matches("点击行为：查看详情") } }
                    tap("Woodpecker")
                } else {
                    tap("本地")
                    // The outgoing Home card has the same title but opens
                    // online details. Only tap the visible local shelf item.
                    await("offline library card") { nodes ->
                        nodes.any { it.matches("导入") } && nodes.any { it.matches("下载队列") } &&
                            nodes.none { it.matches("继续阅读") || it.matches("设置") } &&
                            nodes.count { it.matches("Woodpecker") } == 1 && nodes.click("Woodpecker")
                    }
                }
                expect("第 1 页")
            }
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(page)
        instrument.sendStatus(0, Bundle().apply { putString("issueDigest", digest.joinToString("") { "%02x".format(it) }) })
    }

    // Wait for the queue's Room transaction, not merely a staged file or a notification.
    private fun downloadedPage(): ByteArray {
        val path = activity.getDatabasePath("revenera.db").path
        val deadline = SystemClock.elapsedRealtime() + 120_000
        val id = "source_key='xkcd' AND comic_id='614'"
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            var last = "no task"
            do {
                db.rawQuery("SELECT status,error_message FROM download_tasks WHERE $id", null).use {
                    if (it.moveToFirst()) {
                        last = it.getString(0)
                        check(last != "ERROR") { "Download failed: ${it.getString(1)}" }
                    }
                }
                db.rawQuery(
                    "SELECT directory FROM local_comics JOIN history USING(source_key,comic_id) " +
                        "JOIN favorite_items USING(source_key,comic_id) WHERE $id AND history.ep=1 AND history.page=1 " +
                        "AND history.max_page=1 AND history.title='Woodpecker' AND folder_name='默认'", null,
                ).use {
                    if (it.moveToFirst()) {
                        val folder = File(it.getString(0), "images")
                        val file = checkNotNull(folder.listFiles()).single { f -> f.nameWithoutExtension == "1" }
                        return file.readBytes().also { bytes -> check(bytes.isNotEmpty()) }
                    }
                }
                Thread.sleep(500)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("Expected xkcd 614 on the shelf, in favorites and history, last task: $last")
        }
    }

    // Query only the disposable emulator's own data, without opening another Room writer.
    private fun checkPosition(chapter: Int, page: Int) {
        val path = activity.getDatabasePath("revenera.db").path
        val deadline = SystemClock.elapsedRealtime() + 120_000
        var last = "no record"
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            do {
                db.rawQuery("SELECT ep,page FROM history WHERE source_key='local' AND title='chapters'", null).use {
                    if (it.moveToFirst()) {
                        last = "chapter ${it.getInt(0)} page ${it.getInt(1)}"
                        if (it.getInt(0) == chapter && it.getInt(1) == page) return
                    }
                }
                Thread.sleep(500)
            } while (SystemClock.elapsedRealtime() < deadline)
        }
        error("Expected chapter $chapter page $page in Room, found $last")
    }

    private fun installAndArrange() {
        expect("历史")
        runBlocking {
            val manager = activity.comicSourceManager
            check(manager.initialize().isEmpty())
            for (name in listOf("Alpha", "Beta")) {
                val key = "a5_" + name.lowercase()
                manager.install("""
                    class Ranking extends ComicSource {
                        key = '$key'; name = '$name'; version = '1.0.0';
                        categoryComics = {ranking: {options:['week-本周','fail-故障榜'], load(period, page) {
                            if(period==='fail') throw Error('fixture');
                            return {comics:[{id:'42',title:'$name 榜首'}],maxPage:1};
                        }}};
                        comic = {loadInfo(id) {return {title:'$name 详情 '+id,cover:''};}};
                    }
                """.trimIndent(), "$key.js")
            }
        }
        modules()
        expect("尚未安装模块包")
        choose("从文件安装模块", asset(sample))
        expect("acf97fc8 1fa364a3 ffd5e988 cce9ced9 730ce874 24808910 41bccb96 7e2c9ffd")
        tap("我已核对发布者指纹")
        tap("安装")
        expect("显示 $first")
        tap("自定义首页")
        for (label in listOf("每日推荐", "快捷入口", "继续阅读")) tap("隐藏$label")
        tap("添加模块")
        tap(first)
        expect("拖动$first")
        tap("添加模块")
        tap("再添加一份 $first")
        expect("拖动$second")
        dragAbove(second, first)
        tap("完成")
        expect("v1.2.0 · 未授权", 2)
        configure(second, "排行列表", "Alpha")
        expect("Alpha 榜首")
        configure(first, "漫画网格", "Beta")
        expect("Beta 榜首")

        // Same comic ID in both sources. A failing query in one instance must not disable its sibling.
        configure(first, "排行列表", "Alpha", "故障榜")
        expect("排行加载失败")
        openAndReturn("Alpha")
        configure(first, "漫画网格", "Beta")
        openAndReturn("Beta")
        modules()
        tap("自定义首页")
        tap("隐藏$first")
        tap("完成")
        openAndReturn("Alpha")
    }

    private fun restartAndRecover() {
        expect("Alpha 榜首")
        modules()
        toggle("显示 $first", false)
        toggle("显示 $second", true)
        expect("v1.2.0 · 已启用 · 已授权 1/1")
        val catalog = File(activity.noBackupFilesDir, "home-packages.preferences_pb")
        val before = catalog.readBytes()
        tap(first)
        val broken = asset("weekly-ranking-1.3.0.rvp")
        broken.writeBytes(broken.readBytes().let { it.copyOf(it.size - 1) })
        choose("从文件更新", broken)
        expect("模块包损坏、未签名或格式不受支持")
        check(before.contentEquals(catalog.readBytes()))
        tap("自定义首页")
        tap("添加模块")
        tap(first)
        order(second, first)
        tap("完成")
        for ((instance, source, view) in listOf(
            Triple(second, "Alpha", "排行列表"), Triple(first, "Beta", "漫画网格"),
        )) {
            expect("$source 榜首")
            tap("配置$instance")
            selected(view)
            selected(sourceLabel(source))
            selected("本周")
            toggle(permission, true)
            tap("取消")
        }
        openAndReturn("Beta")
        modules()
        uninstall(forget = false)
        choose("从文件安装模块", asset(sample))
        expect("签名与本机记录一致")
        tap("安装")
        expect("v1.2.0 · 已启用 · 已授权 0/1")
        tap("自定义首页")
        order(second, first)
        tap("完成")
        expect("v1.2.0 · 未授权", 2)
        modules()
        uninstall(forget = true)
        runBlocking {
            for (key in listOf("a5_alpha", "a5_beta")) check(activity.comicSourceManager.remove(key))
        }
    }

    private fun offlineReading() {
        check(runBlocking { activity.comicSourceManager.initialize() }.isEmpty())
        expect("自定义首页")
        tap("自定义首页")
        tap("添加模块")
        tap("快捷入口")
        expect("拖动快捷入口")
        tap("恢复默认")
        expect("拖动每日推荐")
        expect("拖动继续阅读")
        tap("完成")
        expect("还没有漫画源")
        modules()
        tap("自定义首页")
        tap("隐藏快捷入口")
        tap("完成")
        readWithHiddenShortcuts()
    }

    private fun readWithHiddenShortcuts() {
        tap("书库")
        tap("本地漫画")
        tap("导入")
        tap("单个归档")
        val book = document("离线样书.cbz")
        ZipOutputStream(book.outputStream()).use { zip ->
            val page = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
            page.eraseColor(0xff3355aa.toInt())
            zip.putNextEntry(ZipEntry("01.png"))
            check(page.compress(Bitmap.CompressFormat.PNG, 100, zip))
            zip.closeEntry()
            page.recycle()
        }
        choose("继续", book)
        tap("离线样书")
        expect("第 1 页")
    }

    private fun modules() {
        tap("设置")
        tap("模块")
        expect("从文件安装模块")
    }

    private fun sourceLabel(name: String) = "$name · a5_${name.lowercase()}"

    private fun configure(instance: String, view: String, source: String, period: String = "本周") {
        tap("配置$instance")
        tap(view)
        tap(sourceLabel(source))
        tap(period)
        selected(view)
        selected(sourceLabel(source))
        selected(period)
        toggle(permission, false)
        tap(permission)
        toggle(permission, true)
        tap("保存")
    }

    private fun openAndReturn(name: String) {
        tap("$name 榜首")
        expect("$name 详情 42")
        main { activity.onBackPressedDispatcher.onBackPressed() }
        expect("配置$second")
    }

    private fun uninstall(forget: Boolean) {
        tap(first)
        tap("卸载模块")
        if (forget) tap("同时清除首页位置")
        tap("确认卸载")
        expect("尚未安装模块包")
    }

    private fun document(name: String) = File(activity.cacheDir, "reader-share/$name")
        .also { it.parentFile!!.mkdirs() }

    private fun asset(name: String) = document(name).apply {
        instrument.context.assets.open(name).use { writeBytes(it.readBytes()) }
    }

    // Substitute only the system picker. The app still reads the content URI and verifies the original bytes.
    private fun choose(label: String, file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.reader.share", file)
        val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("*/*")
        }
        val result = Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
        val monitor = instrument.addMonitor(filter, result, true)
        try {
            tap(label)
            check(monitor.hits == 1) { "Document picker did not open for $label" }
        } finally {
            instrument.removeMonitor(monitor)
        }
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrument.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun roots() = WindowInspector.getGlobalWindowViews().asReversed()
        .flatMap { it.allViews.filter { view -> view.isAttachedToWindow && view.isLaidOut && view.isShown }
            .filterIsInstance<RootForTest>().toList() }

    private fun SemanticsNode.matches(label: String) =
        label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    private fun await(label: String, accept: (List<SemanticsNode>) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 120_000
        do {
            if (main { accept(roots().flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }) }) return
            Thread.sleep(120)
        } while (SystemClock.elapsedRealtime() < deadline)
        val labels = main {
            roots().flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }.distinct().take(50)
        }
        error("Timed out waiting for $label, UI=$labels")
    }

    private fun expect(label: String, count: Int = 1) = await(label) { nodes ->
        nodes.count { it.matches(label) } >= count
    }

    private fun tap(label: String) {
        Log.i("HomeAcceptance", "Tap $label")
        await(label) { it.click(label) }
    }

    private fun List<SemanticsNode>.click(label: String): Boolean {
        val button = firstOrNull {
            it.matches(label) && SemanticsActions.OnClick in it.config && SemanticsProperties.Disabled !in it.config
        } ?: return false
        check(button.config[SemanticsActions.OnClick].action!!.invoke())
        return true
    }

    private fun selected(label: String) = await(label) { nodes ->
        nodes.any { it.matches(label) && it.config.getOrNull(SemanticsProperties.Selected) == true }
    }

    private fun toggle(label: String, enabled: Boolean) = await(label) { nodes ->
        val value = if (enabled) ToggleableState.On else ToggleableState.Off
        nodes.any { it.matches(label) && it.config.getOrNull(SemanticsProperties.ToggleableState) == value }
    }

    private fun order(top: String, below: String) = await("order $top, $below") { nodes ->
        val a = nodes.firstOrNull { it.matches("拖动$top") } ?: return@await false
        val b = nodes.firstOrNull { it.matches("拖动$below") } ?: return@await false
        a.boundsInRoot.center.y < b.boundsInRoot.center.y
    }

    private fun dragAbove(from: String, to: String) {
        order(to, from)
        val (view, start, end) = main {
            val root = roots().first { it.semanticsOwner.getAllSemanticsNodes(true).any { it.matches("拖动$from") } }
            fun grip(name: String) = root.semanticsOwner.getAllSemanticsNodes(true)
                .single { it.matches("拖动$name") }.boundsInRoot.center
            Triple(root as View, grip(from), grip(to))
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset) = main {
            val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val position = MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = 1f; size = 1f }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(finger),
                arrayOf(position), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, start)
        Thread.sleep(ViewConfiguration.getLongPressTimeout() + 180L)
        repeat(8) {
            send(MotionEvent.ACTION_MOVE, start + (end - start) * ((it + 1) / 8f))
            Thread.sleep(32)
        }
        send(MotionEvent.ACTION_UP, end)
        order(from, to)
    }
}
