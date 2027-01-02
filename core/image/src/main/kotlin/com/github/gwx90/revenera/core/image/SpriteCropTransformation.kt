package com.github.gwx90.revenera.core.image

import android.content.Context
import android.graphics.Bitmap
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import com.github.gwx90.revenera.core.rustbridge.mediaSprite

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
        fun parse(url: String): SpriteCropTransformation? = mediaSprite(url)?.let {
            SpriteCropTransformation(it.left, it.right, it.top, it.bottom)
        }

        fun strip(url: String): String = mediaSprite(url)?.original ?: url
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
