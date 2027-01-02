package com.github.gwx90.revenera.feature.settings

import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.network.ProxySpecParser
import kotlinx.serialization.json.*

internal enum class Section(val id: String, val title: String, val hint: String, vararg rows: Pair<String, String>) {
    DISCOVER("discover", "发现", "列表、搜索、推荐与屏蔽词",
        "initialPage" to "启动页", "comicDisplayMode" to "漫画卡片", "comicTileScale" to "卡片缩放",
        "comicListDisplayMode" to "列表翻页方式", "explore_pages" to "发现页与顺序",
        "categories" to "分类页与顺序", "favorites" to "网络收藏与顺序",
        "searchSources" to "搜索范围", "defaultSearchTarget" to "默认搜索目标",
        "autoAddLanguageFilter" to "自动添加语言筛选", "dailyRecommendations" to "每日推荐",
        "showFavoriteStatusOnTile" to "在卡片上显示收藏状态", "showHistoryStatusOnTile" to "在卡片上显示阅读状态",
        "reverseChapterOrder" to "默认倒序显示章节", "blockedWords" to "漫画屏蔽词", "blockedCommentWords" to "评论屏蔽词"),
    READER("reader", "阅读", "全局、此设备与单本设置",
        "deviceSpecificSettings" to "此设备", "comicSpecificSettings" to "单本漫画",
        "privateReading" to "私密阅读",
        "readerMode" to "阅读方向", "readerScreenPicNumberForPortrait" to "竖屏每页图片数",
        "readerScreenPicNumberForLandscape" to "横屏每页图片数", "showSingleImageOnFirstPage" to "首页只显示一张",
        "enableTapToTurnPages" to "点击翻页", "reverseTapToTurnPages" to "反向点击翻页",
        "enablePageAnimation" to "翻页动画", "autoPageTurningInterval" to "自动翻页间隔（秒）",
        "enableDoubleTapToZoom" to "双击缩放", "enableLongPressToZoom" to "长按缩放",
        "longPressZoomPosition" to "长按放大位置", "limitImageWidth" to "限制图片宽度",
        "enableTurnPageByVolumeKey" to "音量键翻页", "enableClockAndBatteryInfoInReader" to "显示时钟和电量",
        "showPageNumberInReader" to "显示页码", "showSystemStatusBar" to "显示系统状态栏",
        "quickCollectImage" to "快速收藏图片", "preloadImageCount" to "预载图片数",
        "readerScrollSpeed" to "滚动速度", "showChapterComments" to "显示章节评论",
        "showChapterCommentsAtEnd" to "章末嵌入评论", "enableCustomImageProcessing" to "启用自定义图片处理",
        "customImageProcessing" to "图片处理脚本"),
    APPEARANCE("appearance", "外观", "主题、动态取色与触感",
        "theme_mode" to "颜色模式", "color" to "主题色", "manualColor" to "手动主题色",
        "floatingBar" to "悬浮底栏", "floatingBarSearch" to "在悬浮栏显示搜索", "hapticFeedback" to "触感反馈"),
    MODULES("modules", "模块", "调整首页、安装模块与管理授权"),
    FAVORITES("favorites", "本地收藏", "收藏夹、阅读顺序与追更",
        "localFavoritesFirst" to "优先本地收藏", "autoCloseFavoritePanel" to "收藏后自动关闭面板",
        "newFavoriteAddTo" to "新收藏位置", "moveFavoriteAfterRead" to "阅读后移动到",
        "quickFavorite" to "快速收藏夹", "onClickFavorite" to "点按收藏时", "followUpdatesFolder" to "追更收藏夹"),
    APP("app", "应用", "语言、存储、备份与同步",
        "language" to "应用语言", "cacheSize" to "图片缓存上限（MiB）", "webdav" to "WebDAV",
        "disableSyncFields" to "备份及同步时排除", "dataVersion" to "同步版本",
        "authorizationRequired" to "生物识别锁", "deviceId" to "本机标识"),
    NETWORK("network", "网络", "代理、DNS 与下载",
        "proxy" to "代理", "enableDnsOverrides" to "启用 DNS 覆写", "dnsOverrides" to "DNS 覆写规则",
        "sni" to "启用 TLS SNI", "downloadThreads" to "下载线程数",
        "comicSourceListUrl" to "漫画源目录地址", "customComicSourceListUrl" to "自定义源目录地址"),
    ABOUT("about", "关于", "版本、许可与更新", "checkUpdateOnStart" to "启动时检查更新"),
    DEBUG("debug", "调试", "漫画源、日志与 JavaScript", "ignoreBadCertificate" to "忽略漫画请求的证书错误");

    val fields = rows.toMap()
    val sharedKey = "settings.$id"

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

internal val sectionGroups = listOf(
    listOf(Section.DISCOVER, Section.READER, Section.APPEARANCE, Section.MODULES, Section.FAVORITES),
    listOf(Section.APP, Section.NETWORK),
    listOf(Section.ABOUT, Section.DEBUG),
)

internal val fieldLabels = Section.entries.flatMap { it.fields.entries }.associate { it.toPair() }
internal val syncChoices = fieldLabels.filterKeys { it !in AppSettingsStore.NON_SYNCABLE_KEYS && it != "dataVersion" } +
    ("searchHistory" to "搜索历史")
internal val palette = mapOf("purple" to "紫色", "blue" to "蓝色", "cyan" to "青色", "green" to "绿色",
    "yellow" to "黄色", "orange" to "橙色", "red" to "红色", "pink" to "粉色")
internal val options = mapOf(
    "theme_mode" to mapOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"),
    "color" to (mapOf("system" to "跟随壁纸动态取色") + palette),
    "manualColor" to palette,
    "comicDisplayMode" to mapOf("detailed" to "详细", "brief" to "简洁"),
    "comicListDisplayMode" to mapOf("paging" to "分页", "continuous" to "连续滚动"),
    "initialPage" to mapOf("0" to "首页", "1" to "收藏", "2" to "发现", "3" to "分类"),
    "autoAddLanguageFilter" to mapOf("none" to "无", "chinese" to "中文", "english" to "英语", "japanese" to "日语"),
    "readerMode" to mapOf("galleryLeftToRight" to "左翻至右", "galleryRightToLeft" to "右翻至左",
        "galleryTopToBottom" to "从上到下翻页", "continuousTopToBottom" to "从上到下连续滚动",
        "continuousLeftToRight" to "从左到右连续滚动", "continuousRightToLeft" to "从右到左连续滚动"),
    "longPressZoomPosition" to mapOf("press" to "按下位置", "center" to "屏幕中央"),
    "quickCollectImage" to mapOf("No" to "关闭", "DoubleTap" to "双击", "Swipe" to "滑动"),
    "newFavoriteAddTo" to mapOf("start" to "开头", "end" to "末尾"),
    "moveFavoriteAfterRead" to mapOf("none" to "保持不动", "start" to "开头", "end" to "末尾"),
    "onClickFavorite" to mapOf("viewDetail" to "查看详情", "read" to "直接阅读"),
    "language" to mapOf("system" to "跟随系统", "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "en-US" to "English"),
)

internal val limits = mapOf(
    "readerScreenPicNumberForLandscape" to 1..5, "readerScreenPicNumberForPortrait" to 1..5,
    "autoPageTurningInterval" to 1..20, "preloadImageCount" to 1..16,
    "downloadThreads" to 1..16, "cacheSize" to 1..65536,
)

internal fun String.linesList() = lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()

internal fun parseField(key: String, text: String): JsonElement {
    val value = text.trim()
    val limit = limits[key]
    return when {
        limit != null -> JsonPrimitive(value.toInt().also { require(it in limit) })
        key == "comicTileScale" || key == "readerScrollSpeed" ->
            JsonPrimitive(value.toFloat().also { require(it in 0.5f..(if (key == "comicTileScale") 1.5f else 3f)) })
        key == "proxy" -> JsonPrimitive(value.also { ProxySpecParser.parse(it) })
        key == "dnsOverrides" -> buildJsonObject {
            for (line in text.linesList()) {
                val host = line.substringBefore('=').trim()
                val ips = line.substringAfter('=', "").trim()
                require(host.isNotEmpty() && ips.isNotEmpty())
                put(host, ips)
            }
        }
        key in listOf("blockedWords", "blockedCommentWords") -> JsonArray(text.linesList().map(::JsonPrimitive))
        key == "customImageProcessing" -> JsonPrimitive(text)
        else -> JsonPrimitive(value)
    }
}

internal fun selectedIds(key: String, ids: List<String>, useDefault: Boolean): JsonElement = when {
    key == "searchSources" && useDefault -> JsonNull
    key == "explore_pages" && ids.isEmpty() && !useDefault -> JsonArray(listOf(JsonPrimitive("#none")))
    key == "disableSyncFields" -> JsonPrimitive(ids.joinToString(","))
    else -> JsonArray(ids.map(::JsonPrimitive))
}

internal data class ReaderLayer(val comicId: String? = null, val source: String? = null) {
    fun enabled(settings: AppSettings): Boolean = (if (comicId == null) settings.deviceSpecificSettings[settings.deviceId]
        else settings.comicSpecificSettings["$comicId@$source"])?.get(AppSettingsStore.ENABLED) == JsonPrimitive(true)
}
