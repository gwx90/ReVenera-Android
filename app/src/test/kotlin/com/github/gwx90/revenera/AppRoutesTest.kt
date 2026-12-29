package com.github.gwx90.revenera

import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppRoutesTest {
    @Test
    fun followExtendsTheStableRuntimeTabOrder() {
        assertEquals(
            listOf(MainTab.HOME, MainTab.FAVORITES, MainTab.EXPLORE, MainTab.CATEGORIES, MainTab.FOLLOW),
            MainTab.entries,
        )
        assertEquals(MainTab.entries, (0..4).map(MainTab::fromIndex))
        assertEquals(listOf("首页", "收藏", "发现", "分类"), MainTab.compactTabs.map { it.title })
        assertEquals(MainTab.HOME, MainTab.fromIndex(-1))
    }

    @Test
    fun initialPageIsClampedToFourMainTabs() {
        assertEquals(0, clampInitialPage(-1))
        assertEquals(0, clampInitialPage(0))
        assertEquals(3, clampInitialPage(3))
        assertEquals(3, clampInitialPage(4))
        assertEquals(3, clampInitialPage(99))
    }

    @Test
    fun onlyHomeUsesTheLowSurfaceLayer() {
        assertEquals(listOf(MainTab.HOME), MainTab.entries.filter { it.usesLowSurface })
    }

    @Test
    fun sourceManagerAndEvaluatorAreDistinctNoArgumentDestinations() {
        assertNotEquals(
            SourcesRoute.serializer().descriptor.serialName,
            DebugEvaluatorRoute.serializer().descriptor.serialName,
        )
        assertEquals(SourcesRoute, Json.decodeFromString<SourcesRoute>("{}"))
        assertEquals(DebugEvaluatorRoute, Json.decodeFromString<DebugEvaluatorRoute>("{}"))
    }

    @Test
    fun catalogRoutePreservesBuiltInAndCustomAddresses() {
        val custom = "https://example.org/漫画/index.json?ref=a%2Fb&lang=zh+CN#latest"
        for (address in BuiltInCatalog.entries.map { it.address } + custom) {
            val route = SourceCatalogRoute(address)
            assertEquals(buildJsonObject { put("address", address) }, Json.encodeToJsonElement(route))
            assertEquals(route, Json.decodeFromString<SourceCatalogRoute>(Json.encodeToString(route)))
        }
    }

    @Test
    fun detailRouteMapsTheOriginalStringKey() {
        val route = SourceDetailRoute("community_01")
        assertEquals(buildJsonObject { put("sourceKey", "community_01") }, Json.encodeToJsonElement(route))
        assertEquals(route, Json.decodeFromString<SourceDetailRoute>(Json.encodeToString(route)))
    }

    @Test
    fun browsingRoutesAcceptMissingOptionalArguments() {
        assertEquals(SearchRoute(), Json.decodeFromString<SearchRoute>("{}"))
        assertEquals(HistoryRoute, Json.decodeFromString<HistoryRoute>("{}"))
        assertEquals(
            CategoryComicsRoute("source", "连载"),
            Json.decodeFromString<CategoryComicsRoute>("""{"sourceKey":"source","category":"连载"}"""),
        )
        assertEquals(
            ComicDetailsRoute("source", "a/b"),
            Json.decodeFromString<ComicDetailsRoute>("""{"sourceKey":"source","comicId":"a/b"}"""),
        )
    }

    @Test
    fun readerRouteStartsAtOneWithoutProgress() {
        assertEquals(
            ReaderRootRoute("s", "id", ep = 1, page = 1, chapterGroup = null),
            Json.decodeFromString<ReaderRootRoute>("""{"sourceKey":"s","comicId":"id"}"""),
        )
    }
}
