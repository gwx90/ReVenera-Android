package com.github.gwx90.revenera.core.image

import android.content.Context
import android.graphics.Bitmap
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation

/** Sprite coordinates use the original bitmap's pixels and exclusive right/bottom edges. */
class SpriteCropTransformation(
    private val xStart: Int,
    private val xEnd: Int,
    private val yStart: Int,
    private val yEnd: Int,
) : Transformation() {
    init {
        require(xStart >= 0 && xStart < xEnd && yStart >= 0 && yStart < yEnd)
    }

    override val cacheKey = "SpriteCropTransformation@x=$xStart-$xEnd&y=$yStart-$yEnd"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        require(xEnd <= input.width && yEnd <= input.height)
        return Bitmap.createBitmap(input, xStart, yStart, xEnd - xStart, yEnd - yStart)
    }

    companion object {
        private val suffix = Regex("""@x=([0-9]+)-([0-9]+)&y=([0-9]+)-([0-9]+)\z""")

        fun parse(url: String): SpriteCropTransformation? {
            val match = suffix.find(url) ?: return null
            val (left, right, top, bottom) = match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
            if (left >= right || top >= bottom) return null
            return SpriteCropTransformation(left, right, top, bottom)
        }

        fun strip(url: String): String = if (parse(url) == null) url else url.substringBeforeLast('@')
    }
}

/** Crop before any resizing. The Coil key includes the crop, the disk key shares the full sheet. */
fun ComicImage.request(context: Context): ImageRequest = ImageRequest.Builder(context).data(this).apply {
    SpriteCropTransformation.parse(url)?.let { crop ->
        size(Size.ORIGINAL)
        allowHardware(false)
        transformations(crop)
    }
}.build()
