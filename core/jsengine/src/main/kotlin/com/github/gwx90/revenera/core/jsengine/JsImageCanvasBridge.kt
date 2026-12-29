package com.github.gwx90.revenera.core.jsengine

interface JsImageCanvasBridge {
    fun copyRange(key: Long, x: Int, y: Int, width: Int, height: Int): Long?
    fun copyAndRotate90(key: Long): Long?
    fun fillImageAt(target: Long, x: Int, y: Int, source: Long)
    fun fillImageRangeAt(target: Long, x: Int, y: Int, source: Long, srcX: Int, srcY: Int, width: Int, height: Int)
    fun width(key: Long): Int
    fun height(key: Long): Int
    fun empty(width: Int, height: Int): Long
    fun release(key: Long) {}
}

object MemoryImageCanvasBridge : JsImageCanvasBridge {
    private data class Image(val width: Int, val height: Int, val pixels: IntArray)
    private val images = mutableMapOf<Long, Image>()
    private var livePixels = 0

    private fun allocate(width: Int, height: Int): Image {
        require(validSize(width, height)) { "图片尺寸无效或过大" }
        val pixels = width * height
        check(images.size < 1024 && livePixels + pixels <= 16_777_216) { "图片占用的内存已超出限制" }
        return Image(width, height, IntArray(pixels))
    }
    private var nextKey = 1L

    @Synchronized
    override fun copyRange(key: Long, x: Int, y: Int, width: Int, height: Int): Long? {
        if (!validSize(width, height)) return null
        val source = images[key] ?: return null
        val copy = allocate(width, height)
        fill(copy, 0, 0, source, x, y, width, height)
        return put(copy)
    }

    @Synchronized
    override fun copyAndRotate90(key: Long): Long? {
        val source = images[key] ?: return null
        val copy = allocate(source.height, source.width)
        for (y in 0 until source.height) for (x in 0 until source.width) {
            val targetX = source.height - y - 1
            val targetY = x
            copy.pixels[targetY * copy.width + targetX] = source.pixels[y * source.width + x]
        }
        return put(copy)
    }

    @Synchronized
    override fun fillImageAt(target: Long, x: Int, y: Int, source: Long) {
        val targetImage = images[target] ?: return
        val sourceImage = images[source] ?: return
        fill(targetImage, x, y, sourceImage, 0, 0, sourceImage.width, sourceImage.height)
    }

    @Synchronized
    override fun fillImageRangeAt(target: Long, x: Int, y: Int, source: Long, srcX: Int, srcY: Int, width: Int, height: Int) {
        val targetImage = images[target] ?: return
        val sourceImage = images[source] ?: return
        fill(targetImage, x, y, sourceImage, srcX, srcY, width, height)
    }

    override fun width(key: Long): Int = synchronized(this) { images[key]?.width ?: 0 }
    override fun height(key: Long): Int = synchronized(this) { images[key]?.height ?: 0 }

    @Synchronized
    override fun empty(width: Int, height: Int): Long {
        return put(allocate(width, height))
    }

    @Synchronized
    override fun release(key: Long) {
        images.remove(key)?.let { livePixels -= it.pixels.size }
    }

    private fun put(image: Image): Long {
        val key = nextKey++
        images[key] = image
        livePixels += image.pixels.size
        return key
    }

    private fun fill(target: Image, x: Int, y: Int, source: Image, srcX: Int, srcY: Int, width: Int, height: Int) {
        require(validSize(width, height)) { "图片尺寸无效或过大" }
        for (row in 0 until height) for (column in 0 until width) {
            val tx = x + column
            val ty = y + row
            val sx = srcX + column
            val sy = srcY + row
            if (tx in 0 until target.width && ty in 0 until target.height && sx in 0 until source.width && sy in 0 until source.height) {
                target.pixels[ty * target.width + tx] = source.pixels[sy * source.width + sx]
            }
        }
    }

    private fun validSize(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height.toLong() <= 16_777_216L
}

/** Keep the original and the returned canvas alive. All intermediate copies
 * belong to this synchronous modifyImage call, including on script failure. */
internal class ImageFrame(
    private val canvas: JsImageCanvasBridge,
) : JsImageCanvasBridge by canvas, AutoCloseable {
    private val allocated = mutableSetOf<Long>()

    override fun copyRange(key: Long, x: Int, y: Int, width: Int, height: Int): Long? =
        canvas.copyRange(key, x, y, width, height)?.also(allocated::add)

    override fun copyAndRotate90(key: Long): Long? = canvas.copyAndRotate90(key)?.also(allocated::add)

    override fun empty(width: Int, height: Int): Long = canvas.empty(width, height).also(allocated::add)

    fun transfer(key: Long): Boolean = allocated.remove(key)

    override fun close() {
        allocated.forEach(canvas::release)
        allocated.clear()
    }
}
