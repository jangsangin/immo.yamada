package immo.yamada

import android.content.Context
import android.os.UserHandle
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

class LockeryModule {
    private val bridges = WeakHashMap<ClassLoader, ColorOsWidgets>()
    @Volatile private var retiring = false

    fun install(module: XposedModule, host: String) {
        if (host !in setOf(WidgetSettings.SYSTEM_UI, WidgetSettings.EDITOR)) return
        runCatching {
            // ColorOS obtains the plugin's class loader from its package context.
            val createPluginContext = Class.forName("android.app.ContextImpl").getDeclaredMethod(
                "createPackageContextAsUser", String::class.java, Int::class.javaPrimitiveType, UserHandle::class.java,
            )
            module.hook(createPluginContext).intercept { chain ->
                val original = chain.proceed()
                val flags = chain.getArg(1) as Int
                if (chain.getArg(0) == WIDGET_PLUGIN && flags and Context.CONTEXT_INCLUDE_CODE != 0) {
                    val hostContext = chain.thisObject as Context
                    (original as? Context)?.let { bridge(module, it, host, hostContext) }
                }
                original
            }
            module.log(Log.INFO, TAG, "Waiting for the widget plugin in $host")
        }.onFailure { logFailure(module, "Could not observe the widget plugin in $host", it) }
    }

    @Synchronized
    private fun bridge(module: XposedModule, pluginContext: Context, host: String, context: Context): ColorOsWidgets? {
        if (retiring) return null
        val loader = pluginContext.classLoader
        return bridges[loader] ?: runCatching {
            ColorOsWidgets(pluginContext, host, context.applicationContext ?: context)
                .also { it.install(module) }
        }.onSuccess {
            bridges[loader] = it
            module.log(Log.INFO, TAG, "Lockery widget bridge installed in $host")
        }.onFailure {
            logFailure(module, "Unsupported widget plugin in $host", it)
        }.getOrNull()
    }

    @Synchronized
    fun snapshot(): List<Array<Any>> = bridges.values.map { it.snapshot() }

    @Synchronized
    fun close() {
        retiring = true
        bridges.values.forEach { it.close() }
        bridges.clear()
    }

    fun restore(module: XposedModule, host: String, snapshots: List<*>) {
        for (saved in snapshots) {
            val state = saved as Array<*>
            bridge(module, state[0] as Context, host, state[1] as Context)?.restore(state)
        }
    }

    private fun logFailure(module: XposedModule, message: String, failure: Throwable) {
        module.log(Log.WARN, TAG, "$message: $failure")
        Log.w(TAG, message, failure)
    }

    private companion object {
        const val TAG = "Lockery"
        const val WIDGET_PLUGIN = "com.oplus.keyguard.style.widgets"
    }
}

