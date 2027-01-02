package com.github.gwx90.revenera.core.database.mapper

import com.github.gwx90.revenera.core.database.entity.DownloadTaskEntity
import com.github.gwx90.revenera.core.database.entity.FavoriteFolderEntity
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.DownloadTask
import com.github.gwx90.revenera.core.model.DownloadTaskStatus
import com.github.gwx90.revenera.core.model.DownloadTaskType
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.FavoriteFolder
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.LocalComic
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Entity <-> domain mapping; the domain layer never sees packed strings. */

fun HistoryEntity.toModel(): HistoryRecord = HistoryRecord(
    comicId = comicId,
    title = title,
    cover = cover,
    updatedAtEpochMs = updatedAt,
    sourceKey = sourceKey,
    subtitle = subtitle,
    ep = ep,
    page = page,
    chapterGroup = chapterGroup,
    readEpisodes = ReadEpisodesCodec.decode(readEpisodes),
    maxPage = maxPage,
    eid = eid,
    groupName = groupName,
)

fun HistoryRecord.toEntity(): HistoryEntity = HistoryEntity(
    comicId = comicId,
    sourceKey = sourceKey,
    title = title,
    subtitle = subtitle,
    cover = cover,
    updatedAt = updatedAtEpochMs,
    ep = ep,
    page = page,
    chapterGroup = chapterGroup,
    readEpisodes = ReadEpisodesCodec.encode(readEpisodes),
    maxPage = maxPage,
    eid = eid,
    groupName = groupName,
)

fun ImageFavoriteComicEntity.toModel(): ImageFavoriteComic = ImageFavoriteComic(
    comicId = comicId,
    title = title,
    sourceKey = sourceKey,
    subtitle = subtitle,
    author = author,
    tags = JsonCodec.decodeStringList(tagsJson),
    translatedTags = JsonCodec.decodeStringList(translatedTagsJson),
    updatedAtEpochMs = updatedAt,
    maxPage = maxPage,
    other = JsonCodec.decodeElementMap(otherJson),
)

fun ImageFavoriteComic.toEntity(): ImageFavoriteComicEntity = ImageFavoriteComicEntity(
    comicId = comicId,
    sourceKey = sourceKey,
    title = title,
    subtitle = subtitle,
    author = author,
    tagsJson = JsonCodec.encodeStringList(tags),
    translatedTagsJson = JsonCodec.encodeStringList(translatedTags),
    updatedAt = updatedAtEpochMs,
    maxPage = maxPage,
    otherJson = JsonCodec.encodeElementMap(other),
)

fun ImageFavoriteItemEntity.toModel(): ImageFavoriteItem = ImageFavoriteItem(
    comicId = comicId,
    sourceKey = sourceKey,
    eid = eid,
    ep = ep,
    epName = epName,
    page = page,
    imageKey = imageKey,
    epMaxPage = epMaxPage,
    isAutoFavorite = isAutoFavorite,
)

fun ImageFavoriteItem.toEntity(): ImageFavoriteItemEntity = ImageFavoriteItemEntity(
    comicId = comicId,
    sourceKey = sourceKey,
    eid = eid,
    ep = ep,
    epName = epName,
    epMaxPage = epMaxPage,
    page = page,
    imageKey = imageKey,
    isAutoFavorite = isAutoFavorite,
)

fun FavoriteFolderEntity.toModel(): FavoriteFolder = FavoriteFolder(
    folderName = folderName,
    orderValue = orderValue,
    syncSourceKey = syncSourceKey,
    syncSourceFolder = syncSourceFolder,
)

fun FavoriteFolder.toEntity(): FavoriteFolderEntity = FavoriteFolderEntity(
    folderName = folderName,
    orderValue = orderValue,
    syncSourceKey = syncSourceKey,
    syncSourceFolder = syncSourceFolder,
)

fun FavoriteItemEntity.toModel(): FavoriteComic = FavoriteComic(
    folderName = folderName,
    comicId = comicId,
    name = name,
    coverPath = coverPath,
    addedTime = addedTime,
    sourceKey = sourceKey,
    author = author,
    tags = JsonCodec.decodeStringList(tagsJson),
    translatedTags = JsonCodec.decodeStringList(translatedTagsJson),
    displayOrder = displayOrder,
    lastUpdateTime = lastUpdateTime,
    hasNewUpdate = hasNewUpdate,
    lastCheckTimeEpochMs = lastCheckTime,
    lastRemoteUpdateEpochSec = lastRemoteUpdate,
)

fun FavoriteComic.toEntity(): FavoriteItemEntity = FavoriteItemEntity(
    folderName = folderName,
    comicId = comicId,
    sourceKey = sourceKey,
    name = name,
    author = author,
    tagsJson = JsonCodec.encodeStringList(tags),
    translatedTagsJson = JsonCodec.encodeStringList(translatedTags),
    coverPath = coverPath,
    addedTime = addedTime,
    displayOrder = displayOrder,
    lastUpdateTime = lastUpdateTime,
    hasNewUpdate = hasNewUpdate,
    lastCheckTime = lastCheckTimeEpochMs,
    lastRemoteUpdate = lastRemoteUpdateEpochSec,
)

fun LocalComicEntity.toModel(): LocalComic = LocalComic(
    comicId = comicId,
    title = title,
    directory = directory,
    cover = cover,
    createdAtEpochMs = createdAt,
    sourceKey = sourceKey,
    subtitle = subtitle,
    tags = JsonCodec.decodeStringList(tagsJson),
    chapters = JsonCodec.decodeChapters(chaptersJson),
    downloadedChapters = JsonCodec.decodeStringSet(downloadedChaptersJson),
)

fun LocalComic.toEntity(): LocalComicEntity = LocalComicEntity(
    comicId = comicId,
    sourceKey = sourceKey,
    title = title,
    subtitle = subtitle,
    tagsJson = JsonCodec.encodeStringList(tags),
    directory = directory,
    chaptersJson = JsonCodec.encodeChapters(chapters),
    cover = cover,
    downloadedChaptersJson = JsonCodec.encodeStringSet(downloadedChapters),
    createdAt = createdAtEpochMs,
)

fun DownloadTaskEntity.toModel(): DownloadTask = DownloadTask(
    taskId = taskId,
    comicId = comicId,
    title = title,
    type = DownloadTaskType.fromKey(taskType),
    sourceKey = sourceKey,
    cover = cover,
    targetDirectory = targetDirectory,
    queueOrder = queueOrder,
    status = DownloadTaskStatus.fromKey(status),
    errorMessage = errorMessage,
    comicDetails = decodeComicDetails(comicDetailsJson),
    requestedChapters = requestedChaptersJson?.let { JsonCodec.decodeStringList(it) },
    images = JsonCodec.decodeImageMap(imagesMapJson),
    archiveUrl = archiveUrl,
    currentChapterIndex = currentChapterIndex,
    currentImageIndex = currentImageIndex,
    downloadedCount = downloadedCount,
    totalCount = totalCount,
    jobId = jobId,
    lastScheduledAt = lastScheduledAt,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
)

fun DownloadTask.toEntity(): DownloadTaskEntity = DownloadTaskEntity(
    taskId = taskId,
    taskType = type.key,
    comicId = comicId,
    sourceKey = sourceKey,
    title = title,
    cover = cover,
    targetDirectory = targetDirectory,
    queueOrder = queueOrder,
    status = status.key,
    errorMessage = errorMessage,
    comicDetailsJson = encodeComicDetails(comicDetails),
    requestedChaptersJson = requestedChapters?.let { JsonCodec.encodeStringList(it) },
    imagesMapJson = if (images.isEmpty()) null else JsonCodec.encodeImageMap(images),
    archiveUrl = archiveUrl,
    currentChapterIndex = currentChapterIndex,
    currentImageIndex = currentImageIndex,
    downloadedCount = downloadedCount,
    totalCount = totalCount,
    jobId = jobId,
    lastScheduledAt = lastScheduledAt,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
)

internal fun encodeComicDetails(details: ComicDetails?): String? {
    if (details == null) return null
    return buildJsonObject {
        put("id", JsonPrimitive(details.id))
        put("sourceKey", JsonPrimitive(details.sourceKey))
        put("title", JsonPrimitive(details.title))
        put("cover", JsonPrimitive(details.cover))
        details.subtitle?.let { put("subtitle", JsonPrimitive(it)) }
        details.description?.let { put("description", JsonPrimitive(it)) }
        if (details.tags.isNotEmpty()) put("tags", JsonPrimitive(JsonCodec.encodeImageMap(details.tags)))
        details.maxPage?.let { put("maxPage", JsonPrimitive(it)) }
        JsonCodec.encodeChapters(details.chapters)?.let { put("chaptersJson", JsonPrimitive(it)) }
    }.toString()
}

internal fun decodeComicDetails(raw: String?): ComicDetails? {
    if (raw.isNullOrBlank()) return null
    val obj = runCatching { JsonCodec.json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject }
        .getOrNull() ?: return null
    fun str(key: String): String? =
        obj[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
    return ComicDetails(
        id = str("id") ?: return null,
        sourceKey = str("sourceKey") ?: "local",
        title = str("title") ?: "",
        cover = str("cover") ?: "",
        subtitle = str("subtitle"),
        description = str("description"),
        maxPage = str("maxPage")?.toIntOrNull(),
        tags = JsonCodec.decodeImageMap(str("tags")),
        chapters = JsonCodec.decodeChapters(str("chaptersJson")),
    )
}
