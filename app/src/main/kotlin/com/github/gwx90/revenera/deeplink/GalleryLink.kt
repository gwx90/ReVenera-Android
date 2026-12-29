package com.github.gwx90.revenera.deeplink

import android.net.Uri
import com.github.gwx90.revenera.core.model.SourceKeys

data class GalleryLink(val sourceKey: String, val comicId: String)

private val numericGallery = Regex("/g/([1-9][0-9]{0,11})/?")
private val tokenGallery = Regex("/g/([1-9][0-9]{0,11}/[0-9a-fA-F]{10})/?")

fun parseGalleryLink(uri: Uri?): GalleryLink? {
    if (uri == null || !uri.scheme.equals("https", ignoreCase = true)) return null
    // Match the full authority and the raw path: no userinfo, lookalike hosts or encoded separators.
    val path = uri.encodedPath ?: return null
    return when (uri.encodedAuthority?.lowercase()?.removeSuffix(":443")) {
        "nhentai.net" -> numericGallery.matchEntire(path)?.let { GalleryLink("nhentai", it.groupValues[1]) }
        "e-hentai.org", "exhentai.org" -> tokenGallery.matchEntire(path)?.let {
            GalleryLink(SourceKeys.EHENTAI, it.groupValues[1].lowercase())
        }
        else -> null
    }
}
