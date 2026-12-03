package immo.yamada

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.text.Collator

internal data class LaunchableApp(val packageName: String, val label: String)

internal object WidgetLaunch {
    private const val LOCKERY = "immo.yamada"

    fun apps(context: Context): List<LaunchableApp> {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val options = manager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .filter { it.activityInfo.exported && it.activityInfo.enabled && it.activityInfo.packageName != LOCKERY }
            .distinctBy { it.activityInfo.packageName }
            .map { LaunchableApp(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(manager).toString()) }
        val ordering = Collator.getInstance(context.resources.configuration.locales[0])
        return listOf(LaunchableApp("", context.getString(R.string.customizer_name))) +
            options.sortedWith { a, b -> ordering.compare(a.label, b.label) }
    }

    fun appearance(context: Context, packageName: String): Pair<String, Drawable?> {
        val manager = context.packageManager
        return runCatching {
            val info = manager.getApplicationInfo(packageName.ifEmpty { LOCKERY }, PackageManager.ApplicationInfoFlags.of(0))
            manager.getApplicationLabel(info).toString() to manager.getApplicationIcon(info)
        }.getOrElse {
            "Yamada" to runCatching { manager.getApplicationIcon(LOCKERY) }.getOrNull()
        }
    }

    fun intent(context: Context, kind: WidgetKind, state: WidgetSettings.State): Intent? {
        val manager = context.packageManager
        val target = when (kind) {
            WidgetKind.PHOTO, WidgetKind.COLLAGE, WidgetKind.APP_SHORTCUT -> launchApp(manager, state.app)
            WidgetKind.CALENDAR -> {
                val calendar = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
                val resolved = manager.resolveActivity(calendar, PackageManager.ResolveInfoFlags.of(0))?.activityInfo
                    ?: return null
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(resolved.packageName, resolved.name))
            }
            WidgetKind.TEXT -> return null
        }
        return target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun launchApp(manager: PackageManager, packageName: String) =
        packageName.takeIf { it.isNotEmpty() }?.let(manager::getLaunchIntentForPackage) ?: lockery()

    private fun lockery() = Intent("immo.yamada.action.EDIT_WIDGETS")
        .setComponent(ComponentName(LOCKERY, "$LOCKERY.MainActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
}
