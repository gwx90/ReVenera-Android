package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.LibraryStrip
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.RecentReadingBook
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.details.ui.ComicCover
import com.github.gwx90.revenera.feature.home.R
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
internal object HomeModuleBindings {
    @Provides @IntoSet fun daily(): HomeModule = DailyModule
    @Provides @IntoSet fun shortcuts(): HomeModule = ShortcutsModule
    @Provides @IntoSet fun continueReading(): HomeModule = ContinueReadingModule
}

internal fun HomeModule.isBuiltIn() =
    this === DailyModule || this === ShortcutsModule || this === ContinueReadingModule

internal object DailyModule : HomeModule {
    override val descriptor = HomeModuleDescriptor(
        HomeLayoutConfig.MODULE_DAILY, R.string.home_daily, defaultOrder = 0,
        data = setOf(HomeData.DAILY),
    )

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) {
        val state = host.state
        if (state.dailyCacheChecked && (state.sourceCount == 0 || state.allSourcesDisabled)) {
            val haptics = LocalReVeneraHaptics.current
            val installed = state.sourceCount > 0
            SourceGuideCard(modifier, installed) {
                haptics.tap()
                host.dispatch(if (installed) HomeAction.ChooseSources else HomeAction.ManageSources)
            }
        } else {
            DailySection(
                state = if (state.dailyCacheChecked) state else state.copy(dailyLoading = true),
                change = { host.dispatch(HomeAction.Refresh) },
                select = { host.dispatch(HomeAction.Filter(it)) },
                onSettled = { batch, key -> host.dispatch(HomeAction.Settled(batch, key)) },
                editing = host.editing,
                modifier = modifier,
            ) { book, _ ->
                host.dispatch(HomeAction.OpenDaily(state.dailyBatch, book.sourceKey to book.id))
            }
        }
    }
}

internal object ShortcutsModule : HomeModule {
    override val descriptor = HomeModuleDescriptor(
        HomeLayoutConfig.MODULE_SHORTCUTS, R.string.home_shortcuts, defaultOrder = 1,
        data = setOf(HomeData.HISTORY_COUNT, HomeData.LOCAL_COUNT, HomeData.IMAGE_COUNT, HomeData.FOLLOW_UNREAD),
    )

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) {
        Strip(host, modifier, null)
    }

    @Composable
    fun Strip(host: HomeModuleHost, modifier: Modifier, module: PackageHomeModule?) {
        val state = host.state
        LibraryStrip(
            counts = remember(state.historyCount, state.localCount, state.followUnreadCount, state.imageFavoriteCount) {
                listOf(state.historyCount, state.localCount, state.followUnreadCount, state.imageFavoriteCount)
            },
            onClick = if (module == null || "open-shortcut" in module.provider.actions) {
                { host.dispatch(HomeAction.Shortcut(it, module)) }
            } else null,
            modifier = modifier,
        )
    }
}

internal object ContinueReadingModule : HomeModule {
    override val descriptor = HomeModuleDescriptor(
        HomeLayoutConfig.MODULE_CONTINUE, R.string.home_continue_reading, defaultOrder = 2,
        data = setOf(HomeData.RECENT),
    )

    override fun hasContent(state: HomeUiState) = state.lastRead != null

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) {
        Card(host, modifier, null)
    }

    @Composable
    fun Card(host: HomeModuleHost, modifier: Modifier, module: PackageHomeModule?) {
        val state = host.state
        val record = state.lastRead
        if (record == null) {
            if (host.editing || module != null) Text(
                "阅读后，会在这里显示最近读过的漫画。",
                modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
            )
            return
        }
        val details = module == null || "open-details" in module.provider.actions
        val resume = module == null || "resume" in module.provider.actions
        val books = state.recent.map { item ->
            val coverKey = sharedCoverKey(module?.origin ?: "home.resume", item.sourceKey, item.comicId)
            RecentReadingBook(
                title = item.title,
                position = "第${item.ep}话 · ${item.page}/${item.maxPage ?: "?"}",
                onOpen = {
                    val key = item.sourceKey to item.comicId
                    if (details) host.dispatch(HomeAction.OpenRecent(key, module))
                    else if (resume) host.dispatch(HomeAction.Resume(key, module))
                },
                cover = {
                    key(coverKey) {
                        ComicCover(
                            item.cover, item.sourceKey, item.comicId,
                            Modifier.sharedComicCover(coverKey).fillMaxSize(),
                        )
                    }
                },
            )
        }
        val main = books.first()
        ContinueReadingBook(
            title = main.title,
            position = main.position,
            progress = record.maxPage?.takeIf { it > 0 }?.let { record.page.toFloat() / it },
            onOpen = main.onOpen,
            onResume = if (resume) ({ host.dispatch(HomeAction.Resume(record.sourceKey to record.comicId, module)) }) else null,
            openLabel = when {
                details -> "打开详情"
                resume -> "继续阅读"
                else -> null
            },
            recent = books.drop(1),
            cover = main.cover,
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SourceGuideCard(modifier: Modifier, installed: Boolean, onOpenSources: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(ReVeneraRadii.Card),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (installed) "尚未启用漫画源" else "还没有漫画源", style = MaterialTheme.typography.titleMediumEmphasized)
            Text(
                if (installed) "开启漫画源即可获取每日推荐。本地阅读和历史记录仍可使用。"
                else "先到漫画源商店挑一个源安装，首页和搜索才会有内容。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(shapes = ButtonDefaults.shapes(), onClick = onOpenSources) {
                Text(if (installed) "选择漫画源" else "去安装源")
            }
        }
    }
}
