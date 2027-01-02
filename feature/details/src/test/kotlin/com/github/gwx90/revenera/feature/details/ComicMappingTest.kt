package com.github.gwx90.revenera.feature.details

import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.feature.details.data.CategoryPartType
import com.github.gwx90.revenera.feature.details.data.ComicMapping
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.details.data.ExploreKind
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.applyLanguageFilterKeyword
import com.github.gwx90.revenera.feature.details.data.buildTagGroups
import com.github.gwx90.revenera.feature.details.data.effectiveLanguage
import com.github.gwx90.revenera.feature.details.data.mergeSelection
import com.github.gwx90.revenera.feature.details.data.parsePageJump
import com.github.gwx90.revenera.feature.details.data.viewMoreJump
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.feature.details.ui.ComicSectionSpec
import com.github.gwx90.revenera.feature.details.ui.sectionOrigins
import com.github.gwx90.revenera.feature.details.ui.sharedCoverKeys
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import com.github.gwx90.revenera.feature.details.data.translatesTags
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.isCurrent
import com.github.gwx90.revenera.feature.details.data.isRead
import com.github.gwx90.revenera.feature.details.data.startChapterGroup
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsUiState
import com.github.gwx90.revenera.feature.details.ui.OpenDetailsReader
import com.github.gwx90.revenera.feature.details.ui.ReadingPoint
import com.github.gwx90.revenera.feature.details.ui.atThumbnail
import com.github.gwx90.revenera.feature.details.ui.openReaderAt
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicMappingTest {
    @Test
    fun legacyReadMarkFollowsOnlyTheSavedIdAfterInsertion() {
        val items = chapterItems(ComicMapping.chapters(linkedMapOf("a" to "A", "c" to "C", "b" to "B"))!!, null)
        val row = HistoryRecord("series", "Title", "", 1L, ep = 2, eid = "b", readEpisodes = setOf("1", "2"))
        fun read(history: HistoryRecord) = items.filter { it.isRead(history) }.map { it.id }
        assertEquals(listOf("a", "b"), read(row))
        assertEquals(listOf("a"), read(row.copy(eid = "removed")))
        assertEquals(listOf("a", "c"), read(row.copy(eid = null)))
        assertEquals(listOf("a"), read(row.copy(readEpisodes = setOf("1"))))
    }

    @Test
    fun continueAndThumbnailFollowTheSavedChapterAfterInsertion() {
        val chapters = linkedMapOf("a" to "Spring", "c" to "NewLeaves", "b" to "Summer")
        val book = ComicMapping.details(mapOf("chapters" to chapters), "demo", "series")
        val history = HistoryRecord("series", "Title", "", 1L, "demo", ep = 2, page = 2, eid = "b")
        val state = ComicDetailsUiState(details = book, history = history, historyReady = true)
        val opened = mutableListOf<Pair<ReadingPoint, String?>>()
        val capture: OpenDetailsReader = { _, point, eid -> opened += point to eid }
        state.resumeReading(capture)
        state.resumeReading(capture, thumbnailIndex = 4)
        book.openReaderAt(chapterItems(book.chapters!!, null)[1], capture)
        book.openReaderAt(open = capture)
        val legacy = state.copy(history = history.copy(eid = null))
        legacy.resumeReading(capture)
        assertEquals(
            listOf(
                ReadingPoint(3, 2) to "b", ReadingPoint(3, 5) to "b",
                ReadingPoint(2, 1) to "c", ReadingPoint() to "a", ReadingPoint(2, 2) to "c",
            ),
            opened,
        )
    }

    @Test
    fun repeatedLegacyIdStaysInItsGroupAfterInsertion() {
        val groups = linkedMapOf(
            "A" to linkedMapOf("b" to "Other"),
            "B" to linkedMapOf("c" to "New", "b" to "Read"),
        )
        val book = ComicMapping.details(mapOf("chapters" to groups), "demo", "series")
        val chapters = checkNotNull(book.chapters)
        val row = HistoryRecord("series", "Title", "", 1L, eid = "b", chapterGroup = 2, readEpisodes = setOf("2-1"))
        val items = chapterItems(chapters, 0) + chapterItems(chapters, 1)
        assertEquals("Read", items.single { it.isRead(row) }.title)
        assertEquals("Read", items.single { it.isCurrent(row) }.title)
        assertEquals(ReadingPoint(2, 1, 2), ComicDetailsUiState(details = book, history = row).readingPoint)
    }

    @Test
    fun groupedResumeFindsTheCurrentGroupAndOneBasedChapterById() {
        val groups = linkedMapOf(
            "Extra" to linkedMapOf("x" to "Extra"),
            "Main" to linkedMapOf("a" to "Spring", "c" to "NewLeaves", "b" to "Summer"),
        )
        val book = ComicMapping.details(mapOf("chapters" to groups), "demo", "series")
        val history = HistoryRecord("series", "Title", "", 1L, "demo", ep = 2, page = 2, chapterGroup = 1, eid = "b")
        val state = ComicDetailsUiState(details = book, history = history, historyReady = true)
        val opened = mutableListOf<Pair<ReadingPoint, String?>>()
        val capture: OpenDetailsReader = { _, point, eid -> opened += point to eid }
        state.resumeReading(capture)
        state.resumeReading(capture, thumbnailIndex = 2)
        book.openReaderAt(open = capture)
        assertEquals("b", chapterItems(book.chapters!!, 1).single { it.isCurrent(history) }.id)
        assertEquals(
            listOf(ReadingPoint(3, 2, 2) to "b", ReadingPoint(3, 3, 2) to "b", ReadingPoint(1, 1, 1) to "x"),
            opened,
        )
    }

    @Test
    fun removedChapterDoesNotRedirectToItsOldPosition() {
        val chapters = linkedMapOf("a" to "Spring", "c" to "NewLeaves")
        val book = ComicMapping.details(mapOf("chapters" to chapters), "demo", "series")
        val history = HistoryRecord("series", "Title", "", 1L, "demo", ep = 2, page = 2, eid = "b")
        val state = ComicDetailsUiState(details = book, history = history, historyReady = true)
        val opened = mutableListOf<String?>()
        val capture: OpenDetailsReader = { _, _, eid -> opened += eid }
        state.resumeReading(capture)
        state.resumeReading(capture, thumbnailIndex = 0)
        assertEquals(listOf("b", "b"), opened)
    }

    @Test
    fun currentChapterUsesIdBeforeLegacyPosition() {
        val chapters = ComicMapping.chapters(linkedMapOf("a" to "Spring", "c" to "NewLeaves", "b" to "Summer"))!!
        val items = chapterItems(chapters, null)
        val history = HistoryRecord("series", "Title", "", 1L, "demo", ep = 2, page = 2, eid = "b")
        assertEquals("b", items.single { it.isCurrent(history) }.id)
        assertEquals("c", items.single { it.isCurrent(history.copy(eid = null)) }.id)
        assertFalse(items.any { it.isCurrent(history.copy(eid = "removed")) })
    }

    @Test
    fun selectedOnlineChapterDoesNotOpenTheOldSecondChapter() {
        val old = ComicMapping.chapters(linkedMapOf("a" to "Spring", "b" to "Summer"))!!
        val latest = ComicMapping.details(
            mapOf(
                "chapters" to linkedMapOf("a" to "Spring", "c" to "NewFall", "b" to "Summer"),
                "tags" to mapOf("artist" to listOf("Leaf"), "genre" to listOf("Nature")),
            ),
            "demo", "series",
        )
        val selected = chapterItems(latest.chapters!!, null).single { it.title == "NewFall" }
        assertEquals("b", old.chapterIds[selected.ep - 1])
        var opened: String? = null
        latest.openReaderAt(selected) { book, point, eid ->
            assertSame(latest, book)
            assertEquals(listOf("Leaf"), book.tags["artist"])
            assertEquals(listOf("Nature"), book.tags["genre"])
            assertEquals(ReadingPoint(2, 1, null), point)
            opened = eid
        }
        assertEquals("c", opened)
        latest.openReaderAt(ReadingPoint(2, 3)) { _, _, eid -> assertEquals("c", eid) }
    }

    @Test
    fun groupedReaderEntriesKeepSourceOrderAndOneBasedPages() {
        val groups = linkedMapOf(
            "I" to linkedMapOf("a" to "First"),
            "II" to linkedMapOf("b" to "First", "c" to "Next"),
        )
        val book = ComicMapping.details(mapOf("chapters" to groups), "demo", "series")
        val entries = mutableListOf<Pair<ReadingPoint, String?>>()
        val capture: OpenDetailsReader = { _, point, eid -> entries += point to eid }
        val selected = chapterItems(book.chapters!!, 1).reversed().first()
        val resume = ReadingPoint(1, 7, 2)
        book.openReaderAt(selected, capture)
        book.openReaderAt(resume, capture)
        book.openReaderAt(resume.atThumbnail(2), capture)
        book.openReaderAt(ReadingPoint(3, 2), capture)
        book.openReaderAt(open = capture)
        book.copy(chapters = null).openReaderAt(open = capture)
        assertEquals(
            listOf(
                ReadingPoint(2, 1, 2) to "c", resume to "b", ReadingPoint(1, 3, 2) to "b",
                ReadingPoint(3, 2) to "c", ReadingPoint(1, 1, 1) to "a", ReadingPoint() to null,
            ),
            entries,
        )
    }

    @Test fun invalidRowsCannotShiftCoversOrLoseGroupedTags() {
        val rows = ComicMapping.comics(listOf(
            mapOf("id" to "  ", "cover" to "ignored"),
            mapOf("id" to "007", "cover" to "wanted", "subTitle" to "guest",
                "tags" to mapOf("a" to listOf("Ocean"), "b" to listOf("Ocean"))),
        ), "demo")
        val comic = rows.single()
        assertEquals("007", comic.title)
        assertEquals("wanted", comic.cover)
        assertEquals("guest", comic.subtitle)
        assertEquals(listOf("Ocean"), comic.tags)
    }

    @Test fun detailsUseTheRequestedIdAndTheSameSummaryFieldsAsListRows() {
        val raw = mapOf("id" to "unrelated", "title" to false, "subtitle" to "", "subTitle" to "guest",
            "maxPage" to -1, "cover" to "cover", "stars" to 3.5)
        val list = requireNotNull(ComicMapping.comic(raw + ("id" to "007"), "demo"))
        val details = ComicMapping.details(raw, "demo", "007")
        assertEquals("007", details.id)
        assertEquals(list.title, details.title)
        assertEquals(list.subtitle, details.subtitle)
        assertEquals(list.cover, details.cover)
        assertEquals(list.stars, details.stars)
        assertNull(details.maxPage)
    }

    @Test
    fun comicCarriesEveryMappedField() {
        val comic = ComicMapping.comic(
            mapOf(
                "id" to "42",
                "title" to "Title",
                "cover" to "https://example.org/c.jpg",
                "subtitle" to "Sub",
                "tags" to listOf("a", "b"),
                "description" to "Desc",
                "maxPage" to 12,
                "language" to "chinese",
                "stars" to 4.5,
            ),
            "demo",
        )!!
        assertEquals("42", comic.id)
        assertEquals("Title", comic.title)
        assertEquals("demo", comic.sourceKey)
        assertEquals(listOf("a", "b"), comic.tags)
        assertEquals(12, comic.maxPage)
        assertEquals(4.5, comic.stars!!, 0.0)
        assertNull(ComicMapping.comic(mapOf("title" to "no id"), "demo"))
    }

    @Test
    fun chaptersDistinguishFlatAndGrouped() {
        val flat = ComicMapping.chapters(linkedMapOf("1" to "One", "2" to "Two"))!!
        assertTrue(flat is ComicChapters.Flat)
        assertEquals(listOf("1", "2"), flat.chapterIds)

        val grouped = ComicMapping.chapters(
            linkedMapOf(
                "Volume A" to linkedMapOf("1" to "One"),
                "Volume B" to linkedMapOf("2" to "Two"),
            ),
        )!!
        assertTrue(grouped is ComicChapters.Grouped)
        assertEquals(listOf("Volume A", "Volume B"), (grouped as ComicChapters.Grouped).groupNames)
        assertNull(ComicMapping.chapters(null))
    }

    @Test
    fun flatChaptersCountFromOneWithNullGroup() {
        val flat = ComicMapping.chapters(linkedMapOf("1" to "One", "2" to "Two"))!!
        val items = chapterItems(flat, groupIndex = null)
        assertEquals(listOf(1, 2), items.map { it.ep })
        assertEquals(listOf(null, null), items.map { it.group })
        assertEquals(listOf("1", "2"), items.map { it.readKey })
        assertEquals(listOf("One", "Two"), items.map { it.title })
    }

    @Test
    fun groupedChaptersRestartAtOneInsideTheirGroup() {
        val grouped = ComicMapping.chapters(
            linkedMapOf(
                "A" to linkedMapOf("1" to "One", "2" to "Two"),
                "B" to linkedMapOf("3" to "Three"),
            ),
        )!!
        val groupA = chapterItems(grouped, groupIndex = 0)
        assertEquals(listOf(1, 2), groupA.map { it.ep })
        assertEquals(listOf(1, 1), groupA.map { it.group })
        assertEquals(listOf("1-1", "1-2"), groupA.map { it.readKey })

        val groupB = chapterItems(grouped, groupIndex = 1)
        assertEquals(listOf(1), groupB.map { it.ep })
        assertEquals(2, groupB.single().group)
        assertEquals("Three", groupB.single().title)
        // The click coordinate the reader receives is the group-local pair.
        assertEquals(2 to 1, groupB.single().group to groupB.single().ep)
    }

    @Test
    fun currentAndReadFollowTheGroupedKeys() {
        val grouped = ComicMapping.chapters(
            linkedMapOf(
                "A" to linkedMapOf("1" to "One", "2" to "Two"),
                "B" to linkedMapOf("3" to "Three"),
            ),
        )!!
        val secondOfA = chapterItems(grouped, groupIndex = 0).last()
        val history = HistoryRecord(
            comicId = "c1",
            title = "Comic",
            cover = "",
            updatedAtEpochMs = 1L,
            sourceKey = "demo",
            ep = 2,
            page = 3,
            chapterGroup = 1,
            readEpisodes = setOf("1-2", "2-1"),
        )
        assertTrue(secondOfA.isCurrent(history))
        assertTrue(secondOfA.isRead(history))
        assertEquals("1-2", secondOfA.readKey)

        val firstOfB = chapterItems(grouped, groupIndex = 1).single()
        assertFalse(firstOfB.isCurrent(history))
        assertTrue(firstOfB.isRead(history))

        // Flat comics never carry a group, so a grouped key must not match.
        val flat = ComicMapping.chapters(linkedMapOf("1" to "One", "2" to "Two"))!!
        val flatSecond = chapterItems(flat, null).last()
        val flatHistory = history.copy(ep = 2, chapterGroup = null, readEpisodes = setOf("2"))
        assertTrue(flatSecond.isCurrent(flatHistory))
        assertTrue(flatSecond.isRead(flatHistory))
        assertFalse(flatSecond.isRead(history))
    }

    @Test
    fun startPointIsGroupOneOnlyForGroupedComics() {
        val grouped = ComicMapping.chapters(linkedMapOf("A" to linkedMapOf("1" to "One")))!!
        val flat = ComicMapping.chapters(linkedMapOf("1" to "One"))!!
        assertEquals(1, startChapterGroup(grouped))
        assertEquals(null, startChapterGroup(flat))
        assertEquals(null, startChapterGroup(null))
    }

    @Test
    fun exploreEntriesAndBlocksCoverTheThreeShapes() {
        val entries = ComicMapping.exploreEntries(
            listOf(
                mapOf("title" to "Parts", "type" to "multiPartPage"),
                mapOf("title" to "Single", "type" to "singlePageWithMultiPart"),
                mapOf("title" to "Paged", "type" to "multiPageComicList"),
                mapOf("title" to "Mixed", "type" to "mixed"),
                mapOf("title" to "Broken", "type" to "unknown"),
            ),
        )
        assertEquals(
            listOf(ExploreKind.MULTI_PART_PAGE, ExploreKind.SINGLE_PAGE_MULTI_PART, ExploreKind.MULTI_PAGE_LIST, ExploreKind.MIXED),
            entries.map { it.kind },
        )
        assertEquals(listOf(0, 1, 2, 3), entries.map { it.index })

        val fromMap = ComicMapping.blocks(mapOf("Popular" to listOf(mapOf("id" to "1", "title" to "A"))), "demo")
        assertEquals("Popular", fromMap.single().title)

        val sections = ComicMapping.blocks(
            listOf(mapOf("title" to "Trending", "viewMore" to mapOf("page" to "category"), "comics" to listOf(mapOf("id" to "2", "title" to "B")))),
            "demo",
        )
        assertEquals("Trending", sections.single().title)
        assertEquals("category", (sections.single().viewMore as Map<*, *>)["page"])
        val sectionJump = parsePageJump(sections.single().viewMore, "Trending")
        assertEquals(TagJump.Kind.CATEGORY, sectionJump.kind)
        assertEquals("Trending", sectionJump.keyword)

        val groupedMap = ComicMapping.page(mapOf("comics" to listOf(mapOf("id" to "3", "title" to "C")), "maxPage" to 4), "demo")
        assertEquals(1, groupedMap.comics.size)
        assertEquals(4, groupedMap.maxPage)

        val mixed = ComicMapping.mixed(
            mapOf(
                "data" to listOf(
                    listOf(mapOf("id" to "4", "title" to "D")),
                    mapOf("title" to "Empty", "comics" to emptyList<Any>()),
                    mapOf("title" to "Section", "viewMore" to "search:all", "comics" to listOf(mapOf("id" to "5", "title" to "E"))),
                ),
                "maxPage" to 2,
            ),
            "demo",
        )
        assertEquals(2, mixed.blocks.size)
        assertEquals("", mixed.blocks.first().title)
        assertEquals("Section", mixed.blocks.last().title)
        assertEquals("all", mixed.blocks.last().viewMoreJump()?.keyword)
        assertEquals(2, mixed.maxPage)
    }

    @Test
    fun categoryParsesFixedRandomAndDynamicParts() {
        val data = ComicMapping.category(
            mapOf(
                "title" to "Browse",
                "parts" to listOf(
                    mapOf("name" to "Tags", "type" to "fixed", "categories" to listOf(mapOf("label" to "Action", "target" to mapOf("page" to "search")))),
                    mapOf("name" to "Random", "type" to "random", "randomNumber" to 3, "categories" to listOf("a", "b")),
                    mapOf("name" to "Dynamic", "type" to "dynamic", "loader" to { }),
                    mapOf("name" to "Missing loader", "type" to "dynamic"),
                ),
            ),
        )!!
        assertEquals("Browse", data.title)
        assertEquals(3, data.parts.size)
        assertEquals(CategoryPartType.FIXED, data.parts[0].type)
        assertEquals("Action", data.parts[0].items.single().label)
        assertEquals(3, data.parts[1].randomNumber)
        assertEquals(CategoryPartType.DYNAMIC, data.parts[2].type)
        assertEquals("Dynamic", data.parts[2].name)
    }

    @Test
    fun optionGroupsSplitKeyValueAndRespectVisibility() {
        val groups = ComicMapping.optionGroups(
            listOf(
                mapOf("label" to "Order", "options" to listOf("new-最新", "hot-热门"), "default" to "hot"),
                mapOf(
                    "label" to "Only A",
                    "options" to listOf("x-X"),
                    "showWhen" to listOf("A"),
                ),
                mapOf(
                    "label" to "Never A",
                    "options" to listOf("y-Y"),
                    "notShowWhen" to listOf("A"),
                ),
                mapOf("label" to "Broken", "options" to listOf("nodash")),
            ),
        )
        assertEquals(3, groups.size)
        assertEquals(linkedMapOf("new" to "最新", "hot" to "热门"), groups[0].options)
        assertEquals("hot", groups[0].defaultValue)
        assertEquals(listOf("hot", "x", "y"), ComicMapping.defaultSelection(groups))
        assertTrue(ComicMapping.visible(groups[1], "A"))
        assertFalse(ComicMapping.visible(groups[1], "B"))
        assertFalse(ComicMapping.visible(groups[2], "A"))
        assertTrue(ComicMapping.visible(groups[2], "B"))
    }

    @Test
    fun languageFilterAppendsToTheKeywordForTheTwoEnglishSources() {
        assertEquals("tag language:english", applyLanguageFilterKeyword("nhentai", "tag", LanguageFilter.ENGLISH))
        assertEquals("tag language:japanese", applyLanguageFilterKeyword("ehentai", " tag ", LanguageFilter.JAPANESE))
        assertEquals("tag", applyLanguageFilterKeyword("nhentai", "tag", LanguageFilter.NONE))
        assertEquals("tag", applyLanguageFilterKeyword("other", "tag", LanguageFilter.ENGLISH))
        assertEquals("tag language:chinese", applyLanguageFilterKeyword("nhentai", "tag language:chinese", LanguageFilter.ENGLISH))
    }

    @Test
    fun sectionMoreTargetsDecodeFromMapStringAndOptions() {
        val fromMap = ComicMapping.blocks(
            listOf(
                mapOf(
                    "title" to "Trending",
                    "comics" to listOf(mapOf("id" to "1", "title" to "A")),
                    "viewMore" to mapOf(
                        "page" to "category",
                        "attributes" to mapOf("category" to "Action", "param" to "p1", "options" to listOf("new")),
                    ),
                ),
            ),
            "demo",
        ).single()
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "p1", listOf("new")), fromMap.viewMoreJump())

        val fromString = ComicMapping.blocks(
            listOf(
                mapOf(
                    "title" to "Top",
                    "comics" to listOf(mapOf("id" to "2", "title" to "B")),
                    "viewMore" to "search:hello world",
                ),
            ),
            "demo",
        ).single()
        assertEquals(TagJump(TagJump.Kind.SEARCH, "hello world"), fromString.viewMoreJump())
        assertEquals(null, ComicMapping.blocks(mapOf("X" to listOf(mapOf("id" to "3", "title" to "C"))), "demo").single().viewMoreJump())
    }

    @Test
    fun gridKeysStayUniqueForRepeatedComics() {
        val comic = Comic(id = "same", title = "Same", sourceKey = "demo")
        val books = listOf(comic, comic.copy(sourceKey = "other"), comic.copy(title = "Again"))
        val keys = books.sharedCoverKeys("search.single")
        assertEquals(sharedCoverKey("search.single", "demo", "same"), keys[0])
        assertEquals(sharedCoverKey("search.single", "demo", "same", 1), keys[2])
        assertEquals(3, keys.distinct().size)
        assertEquals(keys, (listOf(comic.copy(id = "insert")) + books).sharedCoverKeys("search.single").drop(1))
        assertNotEquals(keys, books.sharedCoverKeys("search.aggregate.demo"))

        val section = ComicSectionSpec("Top", books)
        val sections = listOf(section, section.copy(title = ""), section)
        val origins = sections.sectionOrigins("demo#0")
        assertEquals(sharedCoverKey("explore", "demo#0", "Top"), origins.first())
        assertEquals(sharedCoverKey("explore", "demo#0", "Top", 1), origins.last())
        assertEquals(3, origins.distinct().size)
        val all = (origins + sections.sectionOrigins("demo#1")).flatMap { books.sharedCoverKeys(it) }
        assertEquals(18, all.distinct().size)
        assertEquals(origins, (listOf(section.copy(title = "New")) + sections).sectionOrigins("demo#0").drop(1))
    }

    @Test
    fun categoryTargetsKeepTheirJumpOptions() {
        val data = ComicMapping.category(
            mapOf(
                "title" to "Browse",
                "parts" to listOf(
                    mapOf(
                        "name" to "Tags",
                        "type" to "fixed",
                        "categories" to listOf(
                            mapOf(
                                "label" to "Action",
                                "target" to mapOf(
                                    "page" to "category",
                                    "attributes" to mapOf("category" to "Action", "param" to "p9", "options" to listOf("new", "x")),
                                ),
                            ),
                            mapOf("label" to "Legacy", "target" to "search:pirates"),
                        ),
                    ),
                ),
            ),
        )!!
        val items = data.parts.single().items
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "p9", listOf("new", "x")), parsePageJump(items[0].target, items[0].label))
        assertEquals(TagJump(TagJump.Kind.SEARCH, "pirates"), parsePageJump(items[1].target, items[1].label))
    }

    @Test
    fun pageJumpsDecodeOptionsFromBothShapes() {
        val fromMap = parsePageJump(
            mapOf("page" to "search", "attributes" to mapOf("text" to "hello", "options" to listOf("new", null, "", "x"))),
            "",
        )
        assertEquals(TagJump(TagJump.Kind.SEARCH, "hello", null, listOf("new", "", "", "x")), fromMap)
        assertEquals(listOf("new", "b", "c", "x"), mergeSelection(listOf("a", "b", "c", "d"), fromMap.options))
        val fromAction = parsePageJump(
            mapOf("action" to "category", "keyword" to "Action", "param" to "p1", "options" to listOf("a")),
            "",
        )
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "p1", listOf("a")), fromAction)
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Comedy", "p2", emptyList()), parsePageJump("category:Comedy@p2", ""))
        assertEquals(TagJump(TagJump.Kind.SEARCH, "hello"), parsePageJump("search:hello", ""))
    }

    @Test
    fun tagJumpsCoverTheNewAndOldShapes() {
        assertEquals(
            TagJump(TagJump.Kind.CATEGORY, "Action", "p1"),
            parsePageJump(mapOf("page" to "category", "attributes" to mapOf("category" to "Action", "param" to "p1")), "female:anal"),
        )
        assertEquals(
            TagJump(TagJump.Kind.CATEGORY, "Comedy", "p2"),
            parsePageJump(mapOf("action" to "category", "keyword" to "Comedy", "param" to "p2"), "female:anal"),
        )
        assertEquals(
            TagJump(TagJump.Kind.SEARCH, "female:anal"),
            parsePageJump(mapOf("action" to "search", "keyword" to "female:anal"), "female:anal"),
        )
        assertEquals(
            TagJump(TagJump.Kind.SEARCH, "anal"),
            parsePageJump(mapOf("page" to "search", "attributes" to mapOf("text" to "anal")), "female:anal"),
        )
        assertEquals(TagJump(TagJump.Kind.SEARCH, "female:anal"), parsePageJump(null, "female:anal"))
        assertEquals(TagJump(TagJump.Kind.SEARCH, "female:anal"), parsePageJump("garbage", "female:anal"))
    }

    @Test
    fun tagTranslationFollowsLanguageAndCapability() {
        assertFalse(translatesTags("en", Locale.US))
        assertTrue(translatesTags("zh-CN", Locale.US))
        assertTrue(translatesTags("system", Locale.SIMPLIFIED_CHINESE))
        assertEquals(TagVariant.TRADITIONAL, tagVariantFor("zh-TW"))
        assertEquals(TagVariant.TRADITIONAL, tagVariantFor("zh_hk"))
        assertEquals(TagVariant.SIMPLIFIED, tagVariantFor("zh-CN"))
        assertEquals(TagVariant.SIMPLIFIED, tagVariantFor("en", Locale.US))
        assertEquals("zh-cn", effectiveLanguage(" system ", Locale.SIMPLIFIED_CHINESE))
    }

    @Test
    fun missingTitlesAndBadResponsesAreLocalized() {
        val entry = ComicMapping.exploreEntries(listOf(mapOf("type" to "multiPartPage"))).single()
        assertEquals("发现", entry.title)
        assertEquals("无法解析漫画详情", runCatching { ComicMapping.details(null, "source", "id") }.exceptionOrNull()?.message)
        assertEquals(TagVariant.TRADITIONAL, tagVariantFor("zh-Hant"))
    }

    @Test
    fun tagGroupsFallBackToRawTextWithoutATranslator() {
        val groups = buildTagGroups(linkedMapOf("female" to listOf("anal"), "language" to listOf("chinese")), null)
        assertEquals(listOf("female", "language"), groups.map { it.title })
        assertEquals(listOf("anal", "chinese"), groups.flatMap { group -> group.tags.map { it.label } })
        assertEquals("female:anal", groups.first().tags.single().raw)
    }
}