package immo.yamada

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt

internal data class CollageLayer(
    val png: String,
    val x: Float,
    val y: Float = .5f,
    val scale: Float = .7f,
    val rotation: Int = 0,
    val original: Boolean = false,
    val removeBackground: Boolean = false,
) {
    val source get() = WidgetPhoto.Source(png, original)
}

internal object PhotoCollage {
    const val WIDTH = 360
    const val HEIGHT = 154
    const val ASPECT = WIDTH.toFloat() / HEIGHT
    const val LIMIT = 6
    const val MIN_SCALE = .15f
    const val MAX_SCALE = 2f
    const val CORNER_PERCENT = 27

    fun bounds(layer: CollageLayer, bitmap: Bitmap, width: Float, height: Float): RectF {
        val scale = min(height / bitmap.height, width / bitmap.width) * layer.scale
        val halfWidth = bitmap.width * scale / 2f
        val halfHeight = bitmap.height * scale / 2f
        val x = layer.x * width
        val y = layer.y * height
        return RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    }

    fun contains(layer: CollageLayer, bitmap: Bitmap, width: Float, height: Float, x: Float, y: Float): Boolean {
        val bounds = bounds(layer, bitmap, width, height)
        val point = floatArrayOf(x, y)
        Matrix().apply { setRotate(-layer.rotation.toFloat(), bounds.centerX(), bounds.centerY()) }.mapPoints(point)
        if (!bounds.contains(point[0], point[1])) return false
        val column = (((point[0] - bounds.left) / bounds.width()) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val row = (((point[1] - bounds.top) / bounds.height()) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        return bitmap.getPixel(column, row) ushr 24 != 0
    }

    fun drawLayer(canvas: Canvas, layer: CollageLayer, bitmap: Bitmap, bounds: RectF, paint: Paint) {
        val save = canvas.save()
        canvas.rotate(layer.rotation.toFloat(), bounds.centerX(), bounds.centerY())
        canvas.drawBitmap(bitmap, null, bounds, paint)
        canvas.restoreToCount(save)
    }

    fun render(layers: List<CollageLayer>): String {
        if (layers.isEmpty()) return ""
        val images = layers.map { layer -> layer to checkNotNull(WidgetPhoto.bitmap(layer.source, layer.removeBackground)) }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (width in listOf(WIDTH, 288, 216)) {
            val height = (width / ASPECT).roundToInt()
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            for ((layer, bitmap) in images) {
                drawLayer(canvas, layer, bitmap, bounds(layer, bitmap, width.toFloat(), height.toFloat()), paint)
            }
            WidgetPhoto.encode(output)?.let { return it }
        }
        error("Collage exceeds the widget image size limit")
    }

    fun serialize(layers: List<CollageLayer>): String = JSONArray().apply {
        for (layer in layers) put(JSONObject().apply {
            put("png", layer.png)
            put("x", layer.x.toDouble())
            put("y", layer.y.toDouble())
            put("scale", layer.scale.toDouble())
            put("rotation", layer.rotation)
            put("original", layer.original)
            put("removeBackground", layer.removeBackground)
        })
    }.toString()

    fun parse(value: String): List<CollageLayer> {
        val array = runCatching { JSONArray(value) }.getOrNull() ?: return emptyList()
        return (0 until minOf(array.length(), LIMIT)).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val png = item.optString("png").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val x = item.optDouble("x", .5).coerceIn(0.0, 1.0).toFloat()
            val y = item.optDouble("y", .5).coerceIn(0.0, 1.0).toFloat()
            val scale = item.optDouble("scale", .7).coerceIn(MIN_SCALE.toDouble(), MAX_SCALE.toDouble()).toFloat()
            val rotation = item.optInt("rotation", 0).coerceIn(-180, 180)
            CollageLayer(png, x, y, scale, rotation, item.optBoolean("original"), item.optBoolean("removeBackground"))
        }
    }
}
