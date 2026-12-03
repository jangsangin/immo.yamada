package immo.yamada

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
internal class WidgetCardView(
    context: Context,
    private val kind: WidgetKind,
    private val preferences: SharedPreferences? = null,
    private val systemBackground: ((View, WidgetBackground) -> Drawable?)? = null,
    width: Int = ViewGroup.LayoutParams.MATCH_PARENT,
    height: Int = ViewGroup.LayoutParams.MATCH_PARENT,
) : FrameLayout(context) {
    private val label = kind.systemLabel(resources.configuration.locales[0].language)
    private val image = when (kind) {
        WidgetKind.PHOTO, WidgetKind.COLLAGE, WidgetKind.APP_SHORTCUT -> ImageView(context)
        else -> null
    }
    private val text = if (kind in setOf(WidgetKind.PHOTO, WidgetKind.TEXT, WidgetKind.COLLAGE)) TextView(context) else null
    private val calendar = if (kind == WidgetKind.CALENDAR) WidgetCalendarView(context) else null
    private var photoRequest: WidgetBitmaps.Flattened? = null
    private var displayedPhoto: WidgetBitmaps.Flattened? = null
    private var photoJob: Job? = null
    private val photoScope by lazy { CoroutineScope(Dispatchers.Main.immediate) }
    private var renderedApp: String? = null
    private val monochrome by lazy { ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
    private var backgroundMode = WidgetBackground.NONE
    private var backgroundAttempts = 0
    private var materialLayer: View? = null
    private val retryBackground = Runnable { updateBackground() }
    private var registered = false
    private val refreshPreferences = Runnable { if (isAttachedToWindow) refresh() }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (isAttachedToWindow) post(refreshPreferences)
    }

    init {
        layoutParams = ViewGroup.LayoutParams(
            width.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT,
            height.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // The ColorOS lock screen and widget picker already clip their child to the same smooth outline.
        if (preferences == null) {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val radius = min(view.width, view.height) * PhotoCollage.CORNER_PERCENT / 100f
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        contentDescription = label
        image?.let { view ->
            view.scaleType = ImageView.ScaleType.FIT_CENTER
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        text?.let { view ->
            view.gravity = Gravity.CENTER
            view.setTextColor(Color.WHITE)
            view.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            view.maxLines = 2
            view.ellipsize = TextUtils.TruncateAt.END
            val horizontal = (8 * resources.displayMetrics.density).roundToInt()
            val vertical = (4 * resources.displayMetrics.density).roundToInt()
            view.setPaddingRelative(horizontal, vertical, horizontal, vertical)
            view.setAutoSizeTextTypeUniformWithConfiguration(10, 17, 1, TypedValue.COMPLEX_UNIT_SP)
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        calendar?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        refresh()
    }

    fun render(state: WidgetSettings.State) {
        val contentAlpha = state.opacity / 100f
        image?.alpha = contentAlpha
        text?.alpha = contentAlpha
        calendar?.alpha = contentAlpha
        val mode = state.background
        if (backgroundMode != mode) {
            removeMaterialLayer()
            backgroundMode = mode
            invalidateBackground()
        }

        when (kind) {
            WidgetKind.PHOTO -> {
                val scale = state.photoScale / 100f
                image?.scaleX = scale
                image?.scaleY = scale
                image?.colorFilter = if (state.photoGrayscale && state.photoColorReady) monochrome else null
                renderPhoto(state.photoPng, state.fullImageAlpha)
            }
            WidgetKind.COLLAGE -> renderPhoto(state.collagePng, state.fullImageAlpha)
            WidgetKind.APP_SHORTCUT -> {
                if (state.app != renderedApp) {
                    renderedApp = state.app
                    val (appName, icon) = WidgetLaunch.appearance(context, state.app)
                    image?.setImageDrawable(icon)
                    contentDescription = "$label · $appName"
                }
                image?.let { view ->
                    view.scaleX = state.iconScale / 100f
                    view.scaleY = state.iconScale / 100f
                    view.colorFilter = if (state.monochromeIcon) monochrome else null
                }
            }
            WidgetKind.CALENDAR -> calendar?.let { view ->
                view.font = state.calendarFont
                view.setSources(state.calendarHolidays, state.calendarSundayRed, state.anniversaries, state.calendarEvents)
                contentDescription = "$label · ${view.formattedDate()}"
            }
            WidgetKind.TEXT -> {
                val value = state.text.ifBlank { label }
                if (text?.text != value) text?.text = value
                contentDescription = value
            }
        }
    }

    private fun renderPhoto(png: String, fullAlpha: Boolean) {
        val maxEdge = if (kind == WidgetKind.COLLAGE) PhotoCollage.WIDTH else WidgetPhoto.MAX_EDGE
        val request = WidgetBitmaps.Flattened(png, maxEdge, fullAlpha)
        if (photoRequest == request) return
        photoRequest = request
        refreshPhoto()
    }

    private fun refreshPhoto() {
        val request = photoRequest ?: return
        photoJob?.cancel()
        if (request == displayedPhoto) return
        if (request.png.isEmpty()) {
            showPhoto(request, null)
            return
        }
        if (!isAttachedToWindow) return
        val cached = WidgetBitmaps.cached(request)
        if (cached != null) {
            showPhoto(request, cached)
            return
        }
        photoJob = photoScope.launch {
            val bitmap = WidgetBitmaps.load(request)
            if (isAttachedToWindow && request == photoRequest) showPhoto(request, bitmap)
        }
    }

    private fun showPhoto(request: WidgetBitmaps.Flattened, bitmap: Bitmap?) {
        displayedPhoto = request
        image?.setImageBitmap(bitmap)
        text?.text = if (bitmap == null) label else ""
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val prefs = preferences
        if (prefs != null) {
            registered = runCatching { prefs.registerOnSharedPreferenceChangeListener(listener) }.isSuccess
            refresh()
            invalidateBackground()
        }
        if (photoJob?.isActive != true) refreshPhoto()
    }

    override fun onDetachedFromWindow() {
        photoJob?.cancel()
        photoJob = null
        removeCallbacks(retryBackground)
        removeCallbacks(refreshPreferences)
        materialLayer?.replaceBackground(null)
        if (registered) {
            preferences?.unregisterOnSharedPreferenceChangeListener(listener)
            registered = false
        }
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        val prefs = preferences ?: return
        runCatching { WidgetSettings.read(prefs, kind) }.getOrNull()?.let(::render)
    }

    fun invalidateBackground() {
        backgroundAttempts = 0
        removeCallbacks(retryBackground)
        updateBackground()
    }

    private fun updateBackground() {
        if (backgroundMode == WidgetBackground.NONE) {
            background = null
            removeMaterialLayer()
            return
        }
        if (systemBackground != null && !isAttachedToWindow) return
        val target = if (systemBackground == null) this else materialLayer ?: View(context).also {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            it.addOnLayoutChangeListener { layer, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    if (layer === materialLayer && isAttachedToWindow) invalidateBackground()
                }
            }
            addView(it, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            materialLayer = it
        }
        val material = if (target.width > 0 && target.height > 0) {
            systemBackground?.invoke(target, backgroundMode)
        } else null
        if (material != null) {
            target.replaceBackground(material)
            return
        }
        if (target.background == null || systemBackground == null) {
            target.background = GradientDrawable().apply {
                setColor(when {
                    backgroundMode != WidgetBackground.STOCK -> 0x26000000
                    systemBackground == null -> 0x33FFFFFF
                    else -> 0x885E6559.toInt()
                })
            }
        }
        if (systemBackground != null && ++backgroundAttempts <= 12) {
            postDelayed(retryBackground, 250)
        }
    }

    private fun removeMaterialLayer() {
        val layer = materialLayer ?: return
        materialLayer = null
        layer.replaceBackground(null)
        removeView(layer)
    }

    private fun View.replaceBackground(drawable: Drawable?) {
        if (background === drawable) return
        (background as? SystemWidgetBlur.Background)?.release()
        background = drawable
    }
}
