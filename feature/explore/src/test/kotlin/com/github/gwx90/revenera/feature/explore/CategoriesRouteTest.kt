package com.github.gwx90.revenera.feature.explore

import android.os.Looper
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.feature.details.data.ExploreBlock
import com.github.gwx90.revenera.feature.details.data.ExploreEntry
import com.github.gwx90.revenera.feature.details.data.ExploreKind
import com.github.gwx90.revenera.feature.explore.ui.CategoriesRoute
import com.github.gwx90.revenera.feature.explore.ui.CategoriesViewModel
import com.github.gwx90.revenera.feature.explore.ui.CategoryComicsRoute
import com.github.gwx90.revenera.feature.explore.ui.CategoryComicsViewModel
import com.github.gwx90.revenera.feature.explore.ui.ExploreRoute
import com.github.gwx90.revenera.feature.explore.ui.ExploreTab
import com.github.gwx90.revenera.feature.explore.ui.ExploreTabContent
import com.github.gwx90.revenera.feature.explore.ui.ExploreTabState
import com.github.gwx90.revenera.feature.explore.ui.ExploreViewModel
import com.github.gwx90.revenera.feature.explore.ui.RANKING_PARAM
import com.github.gwx90.revenera.feature.explore.ui.RANKING_TITLE
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CategoriesRouteTest {
    @After fun drainWindowCallbacks() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    private val dock = mutableStateOf(0.dp)

    private fun withTab(model: ViewModel? = null, content: @Composable () -> Unit, check: (RootForTest) -> Unit) {
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    CompositionLocalProvider(LocalFloatingDockInset provides dock.value, content = content)
                }
                drainWindowCallbacks()
                check(host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single())
            }
        } finally {
            model?.viewModelScope?.cancel()
        }
    }

    private fun RootForTest.nodes(): List<SemanticsNode> {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        measureAndLayoutForTest()
        return semanticsOwner.getAllSemanticsNodes(true)
    }

    private fun RootForTest.textNode(label: String) = nodes().singleOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
    }

    private fun RootForTest.endPosition(label: String): Float {
        repeat(4) { nodes() }
        val list = nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
        val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f))
        awaitUntil { nodes(); range.value() == range.maxValue() }
        val last = checkNotNull(textNode(label))
        assertFalse(last.boundsInRoot.isEmpty)
        return last.boundsInRoot.bottom
    }

    @Test
    @Config(qualifiers = "en")
    fun translatedSectionUsesOriginalTitleForMore() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0';
                        translation={en:{Start:'Discover', Fresh:'Recent'}};
                        explore=[{title:'Start',type:'multiPartPage',load(){
                            return [];
                        }}];
                    }
                """.trimIndent(), "sections.js")
            }
            val vm = ExploreViewModel(env.manager, env.settings)
            var query = ""
            withTab(vm, {
                ExploreRoute({ _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, text, _ -> query = text }, vm)
            }) { root ->
                awaitUntil { root.textNode("Discover") != null }
                assertEquals("demo#0", vm.state.value.tabs.single().tab.id)
            }
            val tab = vm.state.value.tabs.single().copy(
                loaded = true, loading = false,
                blocks = listOf(ExploreBlock("Fresh", emptyList(), mapOf("page" to "search"))),
            )
            withTab(content = {
                ExploreTabContent(tab, { _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, text, _ -> query = text },
                    {}, {}, {}, source = env.manager.find("demo"))
            }) { root ->
                awaitUntil { root.textNode("Recent") != null }
                assertTrue(root.textNode("更多")!!.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals("Fresh", query)
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h640dp-xxhdpi")
    fun rankingOverflowLoadsTheSelectedCategoryFromPageOne() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0';
                        categoryComics={ranking:{
                            options:['day-今日', 'week-本週', 'month-本月', 'year-今年',
                                'week:5-本週·同人誌', 'week:6-本週·單行本', 'week:7-本週·雜誌&短篇',
                                'week:19-本週·韓漫', 'week:3-本週·寫真&Cosplay', 'week:22-本週·3D&漫畫'],
                            load(option, page) {
                                globalThis.args = [option, page].join('/');
                                return {comics:[], maxPage:1};
                            }
                        }};
                    }
                """.trimIndent(), "ranking.js")
            }
            val vm = CategoryComicsViewModel(env.manager, env.settings)
            withTab(vm, {
                CategoryComicsRoute("demo", RANKING_TITLE, RANKING_PARAM, {}, { _, _, _, _, _ -> }, viewModel = vm)
            }) { root ->
                awaitUntil { root.textNode("今日") != null && !vm.state.value.loading }
                assertEquals("day/1", runBlocking { env.manager.evaluateDebugJs("globalThis.args") })

                val overflow = root.nodes().single {
                    "More options" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
                assertTrue(overflow.config[SemanticsActions.OnClick].action!!.invoke())
                fun popup() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                    .filterIsInstance<RootForTest>().singleOrNull { it !== root }
                awaitUntil { root.nodes(); popup() != null }
                val menu = checkNotNull(popup())
                val last = "本週·3D&漫畫"
                awaitUntil { menu.textNode(last)?.boundsInRoot?.isEmpty == false }
                assertTrue(menu.textNode(last)!!.config[SemanticsActions.OnClick].action!!.invoke())
                awaitUntil {
                    root.nodes()
                    vm.state.value.selection == listOf("week:22") && !vm.state.value.loading
                }
                assertEquals("week:22/1", runBlocking { env.manager.evaluateDebugJs("globalThis.args") })
                awaitUntil { root.nodes(); popup() == null }
            }
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun translatedLabelsKeepRawCategoryAndOptionKeys() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0';
                        translation={en:{Browse:'Index', Tags:'Genres', Action:'Adventure', New:'Latest'}};
                        category={title:'Browse', parts:[{name:'Tags',type:'fixed',
                            categories:[{label:'Action',target:{page:'category',param:'p',options:['a']}}]}]};
                        categoryComics={optionList:[{label:'Order',options:['a-New','b-Hot']}],
                            load(c,p,opts){ globalThis.args=c+p+opts[0]; return {comics:[],maxPage:1}; }};
                    }
                """.trimIndent(), "translated.js")
            }
            val categories = CategoriesViewModel(env.manager)
            var jump = emptyList<String>()
            withTab(categories, {
                CategoriesRoute(
                    { key, name, param, options -> jump = listOf(key, name, param.orEmpty()) + options },
                    { _, _, _ -> }, categories,
                )
            }) { root ->
                awaitUntil { root.textNode("Adventure") != null }
                assertTrue(root.textNode("Index") != null && root.textNode("Genres") != null)
                assertTrue(root.textNode("Adventure")!!.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf("demo", "Action", "p", "a"), jump)
            }
            val comics = CategoryComicsViewModel(env.manager, env.settings)
            withTab(comics, {
                CategoryComicsRoute("demo", "Action", "p", {}, { _, _, _, _, _ -> }, viewModel = comics)
            }) { root ->
                awaitUntil { root.textNode("Latest") != null && !comics.state.value.loading }
                assertEquals("Actionpa", runBlocking { env.manager.evaluateDebugJs("globalThis.args") })
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h620dp-mdpi")
    fun categoriesScrollPastDockAndFilterStartsOnGrid() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0';
                        category={title:'Tags', parts:[{name:'List',type:'fixed',
                            categories:Array.from({length:80}, (_, i) => 'Category ' + i)}]};
                        categoryComics={optionList:[{label:'Order',options:['a-New','b-Hot']}],
                            load(){ return {comics:[],maxPage:1}; }};
                    }
                """.trimIndent(), "tags.js")
            }
            val categories = CategoriesViewModel(env.manager)
            withTab(categories, { CategoriesRoute({ _, _, _, _ -> }, { _, _, _ -> }, categories) }) { root ->
                awaitUntil { root.textNode("Category 79") != null }
                val original = root.endPosition("Category 79")
                dock.value = 96.dp
                assertEquals(96f, original - root.endPosition("Category 79"), 1f)
            }
            val comics = CategoryComicsViewModel(env.manager, env.settings)
            withTab(comics, {
                CategoryComicsRoute("demo", "Tags", null, {}, { _, _, _, _, _ -> }, viewModel = comics)
            }) { root ->
                awaitUntil { root.textNode("New") != null }
                assertEquals(12f, root.textNode("New")!!.boundsInRoot.left, 1f)
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h620dp-mdpi")
    fun exploreFooterScrollsPastOneDockInset() {
        val tab = ExploreTabState(
            ExploreTab("demo", "Demo", ExploreEntry(0, "Today", ExploreKind.MULTI_PART_PAGE)),
            loaded = true, hasMore = false,
            blocks = List(32) { ExploreBlock("Row $it", emptyList()) },
        )
        withTab(content = {
            ExploreTabContent(tab, { _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, {}, {}, {})
        }) { root ->
            val original = root.endPosition("没有更多了")
            dock.value = 96.dp
            assertEquals(96f, original - root.endPosition("没有更多了"), 1f)
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h620dp-mdpi")
    fun exploreRefreshErrorMovesByExactlyOneDockInset() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0';
                        explore=[{title:'Test',type:'multiPageComicList',calls:0,load(){
                            if (this.calls++) throw Error('offline');
                            return {comics:[],maxPage:1};
                        }}];
                    }
                """.trimIndent(), "explore.js")
            }
            val vm = ExploreViewModel(env.manager, env.settings)
            withTab(vm, { ExploreRoute({ _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, vm) }) { root ->
                awaitUntil { root.textNode("没有更多了") != null }
                vm.refresh(0)
                awaitUntil { root.nodes(); vm.state.value.message != null }
                val message = checkNotNull(vm.state.value.message)
                awaitUntil { root.textNode(message) != null }
                repeat(24) { root.nodes() }
                val originalMessage = root.textNode(message)!!.boundsInRoot.bottom
                dock.value = 96.dp
                repeat(4) { root.nodes() }
                assertEquals(96f, originalMessage - root.textNode(message)!!.boundsInRoot.bottom, 1f)
            }
        }
    }

    @Test fun exploreSearchTracksTheDockWithoutLosingItsAction() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            val vm = ExploreViewModel(env.manager, env.settings)
            val searchShown = mutableStateOf(true)
            var searches = 0
            withTab(vm, {
                CompositionLocalProvider(LocalDockSearchShown provides searchShown.value) {
                    ExploreRoute({ _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> searches++ }, vm)
                }
            }) { root ->
                fun actions(label: String) = root.nodes().filter {
                    label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
                assertEquals(1, actions("刷新").size)
                assertEquals(1, actions("管理标签页").size)
                assertTrue(actions("搜索").isEmpty())
                searchShown.value = false
                awaitUntil { actions("搜索").size == 1 }
                assertTrue(actions("搜索").single().config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(1, searches)
            }
        }
    }

    @Test fun categorySwipesKeepEachSourcesScrollAndSelectionAcrossOrderChanges() {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            fun install(key: String) = runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='$key'; name='$key'; version='1.0.0';
                        category={title:'$key page', parts:[{name:'Tags', type:'fixed',
                            categories:Array.from({length:80}, (_, i) => '$key ' + i)}]};
                    }
                """.trimIndent(), "$key.js")
            }
            install("alpha")
            install("beta")
            install("gamma")
            val vm = CategoriesViewModel(env.manager)
            withTab(vm, { CategoriesRoute({ _, _, _, _ -> }, { _, _, _ -> }, vm) }) { root ->
                fun selected(label: String) =
                    root.textNode(label)?.config?.getOrNull(SemanticsProperties.Selected) == true
                fun scroll(source: String): Float {
                    val section = root.textNode("$source page")!!
                    val column = generateSequence(section) { it.parent }
                        .first { SemanticsProperties.VerticalScrollAxisRange in it.config }
                    return column.config[SemanticsProperties.VerticalScrollAxisRange].value()
                }
                fun clickTab(label: String) {
                    assertTrue(root.textNode(label)!!.config[SemanticsActions.OnClick].action!!.invoke())
                    repeat(45) { root.nodes() }
                    assertTrue(selected(label))
                }
                awaitUntil { selected("alpha") }
                root.endPosition("alpha 79")
                val saved = scroll("alpha")
                assertTrue(saved > 0f)
                val pager = root.nodes().single { SemanticsProperties.HorizontalScrollAxisRange in it.config &&
                    SemanticsActions.ScrollToIndex in it.config }
                assertTrue(pager.config[SemanticsActions.ScrollBy].action!!.invoke(pager.size.width.toFloat(), 0f))
                repeat(45) { root.nodes() }
                assertTrue(selected("beta"))
                assertEquals(0f, scroll("beta"), 1f)
                clickTab("gamma")
                clickTab("alpha")
                assertEquals(saved, scroll("alpha"), 1f)
                clickTab("gamma")
                runBlocking { env.manager.remove("alpha") }
                vm.syncSources()
                awaitUntil { root.textNode("alpha") == null }
                assertTrue(selected("gamma"))
                runBlocking { env.manager.remove("gamma") }
                vm.syncSources()
                awaitUntil { root.textNode("gamma") == null && selected("beta") }
                assertTrue(root.nodes().none { SemanticsActions.ScrollToIndex in it.config })
            }
        }
    }

    @Test
    fun resumeReflectsInstallAndRemovalInSameViewModel() {
        ShadowChoreographer.setPaused(true)
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { environment ->
            val manager = environment.manager
            val vm = CategoriesViewModel(manager)
            val main = shadowOf(Looper.getMainLooper())
            fun settle() = main.idleFor(Duration.ofMillis(64))
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    val activity = host.get()
                    activity.setContentView(ComposeView(activity).apply {
                        setContent { CategoriesRoute({ _, _, _, _ -> }, { _, _, _ -> }, vm) }
                    })
                    awaitUntil { settle(); !vm.state.value.loading }
                    assertTrue(vm.state.value.sources.isEmpty())

                    host.pause()
                    runBlocking {
                        manager.install(script("zeta"), "zeta.js")
                        manager.install(script("alpha"), "alpha.js")
                    }
                    host.resume()
                    settle()
                    assertEquals(listOf("zeta", "alpha"), vm.state.value.sources.map { it.sourceKey })
                    awaitUntil { settle(); vm.state.value.sources.all { it.parts.single().items.isNotEmpty() } }
                    val loaded = vm.state.value
                    host.pause().resume()
                    settle()
                    assertSame(loaded, vm.state.value)

                    host.pause()
                    runBlocking { manager.remove("zeta") }
                    host.resume()
                    settle()
                    assertEquals("alpha", vm.state.value.sources.single().sourceKey)
                    host.pause()
                    runBlocking { manager.remove("alpha") }
                    host.resume()
                    settle()
                    assertTrue(vm.state.value.sources.isEmpty())
                }
            } finally {
                vm.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun lateSuccessAndFailureCannotUpdateShiftedOrReinstalledSources() = runBlocking {
        ExploreTestEnvironment(ApplicationProvider.getApplicationContext()).use { environment ->
            val manager = environment.manager
            manager.install("""
                class Pending extends ComicSource {
                    key = 'pending';
                    name = 'Pending';
                    version = '1.0.0';
                    category = {title: 'Browse', parts: [
                        {name: 'Slow', type: 'dynamic', loader() {
                            return new Promise(resolve => { globalThis.finishTags = resolve; });
                        }},
                        {name: 'Broken', type: 'dynamic', loader() {
                            return new Promise((_, reject) => { globalThis.failTags = reject; });
                        }}
                    ]};
                }
            """.trimIndent(), "pending.js")
            manager.install(script("alpha"), "alpha.js")
            val vm = CategoriesViewModel(manager)
            val main = shadowOf(Looper.getMainLooper())
            try {
                awaitUntil {
                    main.idle()
                    vm.state.value.sources.lastOrNull()?.parts?.single()?.items?.isNotEmpty() == true
                }
                val pending = vm.viewModelScope.coroutineContext.job.children.toList()
                assertEquals(2, pending.size)
                manager.remove("pending")
                manager.install(script("pending"), "pending.js")
                vm.syncSources()
                awaitUntil {
                    main.idle()
                    vm.state.value.sources.map { it.parts.singleOrNull()?.items?.singleOrNull()?.label } ==
                        listOf("alpha", "pending")
                }
                val loaded = vm.state.value
                manager.evaluateDebugJs("globalThis.finishTags(['old']); globalThis.failTags(Error('old')); true")
                awaitUntil { main.idle(); pending.all { it.isCompleted } }
                assertSame(loaded, vm.state.value)
            } finally {
                vm.viewModelScope.cancel()
            }
        }
    }

    private fun script(key: String) = """
        class Demo extends ComicSource {
            key = '$key';
            name = '$key';
            version = '1.0.0';
            category = {title: 'Browse', parts: [
                {name: 'Tags', type: 'dynamic', loader() { return ['$key']; }}
            ]};
        }
    """.trimIndent()
}
