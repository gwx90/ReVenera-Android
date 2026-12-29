package com.github.gwx90.revenera.core.model

/**
 * Canonical source identifiers.
 *
 * Use `sourceKey: String` throughout the app and [LOCAL] for local comics.
 * The backup importer resolves Flutter's integer `ComicType` hashes to these
 * string keys before storing any records.
 */
object SourceKeys {
    const val LOCAL: String = "local"

    const val PICACG: String = "picacg"
    const val COPY_MANGA: String = "copy_manga"
    const val BAIHEHUI: String = "baihehui"
    const val JM: String = "jm"
    const val EHENTAI: String = "ehentai"
}
