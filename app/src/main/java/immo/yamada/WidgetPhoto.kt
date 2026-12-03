package immo.yamada

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

internal object WidgetPhoto {
    private const val LEGACY_ALPHA = 179
    const val MAX_EDGE = 200
    private const val MAX_ENCODED_LENGTH = 230_000
    private const val SOLID_TOLERANCE = 16
    private const val EDGE_TOLERANCE = 30

    data class Source(val png: String, val original: Boolean, val fullAlpha: Boolean = original)

    fun prepareSource(resolver: ContentResolver, uri: Uri): Source {
        val source = ImageDecoder.createSource(resolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val width = info.size.width
            val height = info.size.height
            val factor = (MAX_EDGE.toFloat() / maxOf(width, height)).coerceAtMost(1f)
            decoder.setTargetSize(
                (width * factor).roundToInt().coerceAtLeast(1),
                (height * factor).roundToInt().coerceAtLeast(1),
            )
        }
        return Source(checkNotNull(encode(bitmap)), original = true)
    }

    fun render(source: Source, removeBackground: Boolean): String {
        return checkNotNull(encode(checkNotNull(bitmap(source, removeBackground, grayscale = false))))
    }

    fun bitmap(source: Source, removeBackground: Boolean, grayscale: Boolean = true): Bitmap? {
        val decoded = decode(source.png) ?: return null
        val original = if (source.fullAlpha) decoded else restoreLegacyAlpha(decoded)
        val bitmap = if (removeBackground) removeSolidBackground(original) else original
        if (!grayscale || !source.original) return bitmap
        val monochrome = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        }
        Canvas(monochrome).drawBitmap(bitmap, null, Rect(0, 0, bitmap.width, bitmap.height), paint)
        return monochrome
    }

    fun restoreLegacyAlpha(bitmap: Bitmap): Bitmap {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (index in pixels.indices) {
            val color = pixels[index]
            val alpha = (Color.alpha(color) * 255f / LEGACY_ALPHA).roundToInt().coerceAtMost(255)
            pixels[index] = (color and 0x00FFFFFF) or (alpha shl 24)
        }
        return Bitmap.createBitmap(pixels, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    }

    private fun removeSolidBackground(bitmap: Bitmap): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val border = ArrayList<Int>(2 * (width + height))
        for (x in 0 until width) {
            border.add(x)
            if (height > 1) border.add((height - 1) * width + x)
        }
        for (y in 1 until height - 1) {
            border.add(y * width)
            if (width > 1) border.add(y * width + width - 1)
        }
        val transparent = border.count { Color.alpha(pixels[it]) < 16 }
        if (transparent * 4 >= border.size) return bitmap
        val buckets = IntArray(4096)
        val representatives = IntArray(4096)
        for (index in border) {
            val color = pixels[index]
            if (Color.alpha(color) < 16) continue
            val key = (Color.red(color) / 16) * 256 + (Color.green(color) / 16) * 16 + Color.blue(color) / 16
            if (buckets[key] == 0) representatives[key] = color
            buckets[key]++
        }
        val background = representatives[buckets.indices.maxBy { buckets[it] }]
        if (border.count { distance(pixels[it], background) <= EDGE_TOLERANCE } * 100 < border.size * 55) {
            return bitmap
        }

        val seen = BooleanArray(pixels.size)
        val queue = IntArray(pixels.size)
        var head = 0
        var tail = 0
        fun enqueue(index: Int) {
            if (seen[index]) return
            seen[index] = true
            val color = pixels[index]
            val alpha = Color.alpha(color)
            val difference = distance(color, background)
            if (alpha >= 16 && difference > EDGE_TOLERANCE) return
            val softenedAlpha = when {
                alpha < 16 || difference <= SOLID_TOLERANCE -> 0
                else -> alpha * (difference - SOLID_TOLERANCE) / (EDGE_TOLERANCE - SOLID_TOLERANCE)
            }
            pixels[index] = if (softenedAlpha == 0) 0 else (color and 0x00FFFFFF) or (softenedAlpha shl 24)
            queue[tail++] = index
        }
        border.forEach(::enqueue)
        while (head < tail) {
            val index = queue[head++]
            val column = index % width
            if (column > 0) enqueue(index - 1)
            if (column + 1 < width) enqueue(index + 1)
            if (index >= width) enqueue(index - width)
            if (index + width < pixels.size) enqueue(index + width)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun distance(first: Int, second: Int) = maxOf(
        abs(Color.red(first) - Color.red(second)),
        abs(Color.green(first) - Color.green(second)),
        abs(Color.blue(first) - Color.blue(second)),
    )

    fun encode(bitmap: Bitmap): String? {
        val bytes = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) return null
        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        return encoded.takeIf { it.length <= MAX_ENCODED_LENGTH }
    }

    fun decode(value: String): Bitmap? = decode(value, MAX_EDGE)

    fun decode(value: String, maxEdge: Int): Bitmap? {
        if (value.isEmpty() || value.length > MAX_ENCODED_LENGTH) return null
        val bytes = Base64.decode(value, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..maxEdge || bounds.outHeight !in 1..maxEdge) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}
