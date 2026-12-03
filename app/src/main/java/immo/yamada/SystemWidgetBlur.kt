package immo.yamada

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.view.SurfaceControl
import android.view.View
import java.lang.reflect.Method
import kotlin.math.min

internal class SystemWidgetBlur(private val context: Context) {
    private val int = Int::class.javaPrimitiveType!!
    private val float = Float::class.javaPrimitiveType!!
    private val root = View::class.java.getMethod("getViewRootImpl")
    private val surface = root.returnType.getMethod("getSurfaceControl")
    private val drawable = type("BlurDrawable").asSubclass(Drawable::class.java)
    private val drawableConstructor = drawable.getConstructor(Context::class.java, SurfaceControl::class.java)
    private val params = type("BlurParam")
    private val wrapping = type("BlurParam\$Wrapping")
    private val mirror = wrapping.getField("MIRRORED_REPEAT").get(null)
    private val paramsConstructor = params.getConstructor(int, int)
    private val setRadius = params.getMethod("setBlurRadius", int)
    private val setType = params.getMethod("setBlurType", int)
    private val setMaterial = params.getMethod("setMaterialParams", int, int, int, wrapping, float, int)
    private val applyParams = drawable.getMethod("setBlurParamsSync", params)
    private val remove = drawable.getMethod("removeBlurDrawable", Boolean::class.javaPrimitiveType)
    private val cornerParams = try {
        type("params.CornerParams")
    } catch (_: ClassNotFoundException) {
        type("CornerParams")
    }
    private val cornerType = Class.forName("${cornerParams.packageName}.CornerType", false, context.classLoader)
    private val smooth = cornerType.getField("G2").get(null)
    private val cornerConstructor = cornerParams.getConstructor(cornerType, float, float)
    private val setCorners = drawable.getMethod("setCornerParams", cornerParams)

    fun create(view: View): Background? {
        val viewRoot = root.invoke(view) ?: return null
        val control = (surface.invoke(viewRoot) as? SurfaceControl)?.takeIf { it.isValid } ?: return null
        val radius = min(view.width, view.height) * PhotoCollage.CORNER_PERCENT / 100f
        (view.background as? Background)?.let { if (it.matches(control, radius)) return it }

        // Use the window blur settings from the ColorOS Seedling material.
        val blur = paramsConstructor.newInstance(0, 63)
        setType.invoke(blur, 2)
        setRadius.invoke(blur, 250)
        setMaterial.invoke(blur, 2, 0x337A7A7A, 0x33262626, mirror, 1f, -1)
        val background = drawableConstructor.newInstance(context, control)
        applyParams.invoke(background, blur)
        setCorners.invoke(background, cornerConstructor.newInstance(smooth, radius, 3f))
        return Background(background, control, radius, remove)
    }

    private fun type(name: String) = Class.forName("com.oplus.posteffect.$name", false, context.classLoader)

    internal class Background(
        private val native: Drawable,
        private val surface: SurfaceControl,
        private val radius: Float,
        private val remove: Method,
    ) : DrawableWrapper(native) {
        fun matches(surface: SurfaceControl, radius: Float) = this.surface === surface && this.radius == radius

        fun release() {
            runCatching { remove.invoke(native, false) }
        }
    }
}
