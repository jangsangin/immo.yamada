package immo.yamada

import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object WidgetBitmaps {
    sealed interface Image {
        val png: String
    }

    data class Layer(val source: WidgetPhoto.Source, val removeBackground: Boolean) : Image {
        override val png get() = source.png
    }

    data class Flattened(override val png: String, val maxEdge: Int, val fullAlpha: Boolean) : Image

    private val cache = object : LruCache<Image, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Image, bitmap: Bitmap) = bitmap.allocationByteCount + 2 * key.png.length
    }

    fun cached(image: Image): Bitmap? = cache.get(image)

    suspend fun load(image: Image): Bitmap? = withContext(Dispatchers.Default) {
        cached(image) ?: runCatching {
            when (image) {
                is Layer -> WidgetPhoto.bitmap(image.source, image.removeBackground)
                is Flattened -> {
                    val decoded = WidgetPhoto.decode(image.png, image.maxEdge)
                    if (decoded != null && !image.fullAlpha) WidgetPhoto.restoreLegacyAlpha(decoded) else decoded
                }
            }
        }.getOrNull()?.also { cache.put(image, it) }
    }
}
