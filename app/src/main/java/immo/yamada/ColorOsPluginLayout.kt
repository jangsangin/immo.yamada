package immo.yamada

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.View
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Where the widget plugin keeps the parts Lockery connects to.
 *
 * Older plugins keep their class names. In 17.00.070 R8 renames everything but pantanal.app and the
 * views, so those parts are found by their short name and checked by signature.
 */
internal abstract class ColorOsPluginLayout(protected val loader: ClassLoader) {
    abstract val name: String
    abstract val loadSingleView: Method
    abstract val modelConstructor: Constructor<*>
    abstract val sendClickState: Method
    abstract val clickState: Constructor<*>

    /** Mutable card definition flows of the view model, before and after the plugin's own filter. */
    abstract val definitionFlows: List<Field>
    abstract val flowValue: Method

    fun compareAndSetFlow(flow: Any): Method = flow.javaClass.getMethod("e", any, any)
        .also { check(it.returnType == bool) { "$it" } }

    abstract fun newWidget(view: View, url: String?, type: Int, cardId: Int): Any

    /** Resolved only in the wallpaper editor, the one host that shows the catalog. */
    abstract fun catalog(): Catalog

    sealed class Catalog(val onCreate: Method) {
        abstract fun refresh(dialog: Dialog)
    }

    /** The catalog's groups come from a method that takes the definitions as its argument. */
    class ArgumentCatalog(
        onCreate: Method,
        val children: Method,
        val groupList: Method,
        private val groupData: Method,
        private val model: Field,
        private val adapter: Field,
        private val setGroupData: Method,
    ) : Catalog(onCreate) {
        override fun refresh(dialog: Dialog) {
            setGroupData.invoke(adapter.get(dialog) ?: return, groupData.invoke(model.get(dialog)))
        }
    }

    /** The dialog builds its groups itself, reading the definitions from the view model's flow. */
    class FlowCatalog(
        onCreate: Method,
        val groups: Method,
        val model: Field,
        val flow: Field,
        private val adapter: Field,
        private val setGroupData: Method,
        private val newFlow: Constructor<*>,
        private val newReadOnlyFlow: Constructor<*>,
    ) : Catalog(onCreate) {
        fun readOnlyFlow(entries: List<*>): Any = newReadOnlyFlow.newInstance(newFlow.newInstance(entries))

        override fun refresh(dialog: Dialog) {
            setGroupData.invoke(adapter.get(dialog) ?: return, groups.invoke(dialog))
        }
    }

    protected val int = Int::class.javaPrimitiveType!!
    protected val bool = Boolean::class.javaPrimitiveType!!
    protected val any = Any::class.java
    protected val string = String::class.java
    protected val list = List::class.java
    protected val card by lazy { type("pantanal.app.Card") }

    protected fun type(name: String): Class<*> = Class.forName(name, false, loader)

    protected fun loadMethod(owner: String, name: String): Method = type(owner).getDeclaredMethod(
        name, Context::class.java, int, type("pantanal.app.bean.CardConfigInfo"), int, int, bool, bool, int,
        type("kotlin.jvm.functions.Function2"),
    )

    protected fun Class<*>.method(name: String, returns: Class<*>, vararg parameters: Class<*>): Method =
        getDeclaredMethod(name, *parameters).apply {
            if (returnType != returns || Modifier.isStatic(modifiers)) throw NoSuchMethodException("$this")
            isAccessible = true
        }

    protected fun Class<*>.field(name: String, type: Class<*>? = null): Field = getDeclaredField(name).apply {
        if (type != null && this.type != type) throw NoSuchFieldException("$this")
        isAccessible = true
    }

    /** Plugins that keep their own class names. */
    private class Named(loader: ClassLoader) : ColorOsPluginLayout(loader) {
        override val name = "named"
        private val model = type("$PACKAGE.container.viewmodel.InstantCardViewModel")
        private val clickType = type("$PACKAGE.container.state.ClickState")
        private val widget = type("$PACKAGE.container.data.InstantCardWidget")
            .getConstructor(View::class.java, card, string, int, int, int)

        override val loadSingleView = loadMethod(CONTROLLER, "loadSingleView")
        override val modelConstructor: Constructor<*> = model.getDeclaredConstructor(
            Context::class.java, Context::class.java, Context::class.java, Context::class.java,
            model.getDeclaredField("lifecycleOwner").type,
            type("$PACKAGE.container.KeyguardStyleWidgetsImpl"),
            type("$PACKAGE.container.viewmodel.WidgetEditViewModel"),
            type("$PACKAGE.container.viewmodel.WidgetsContainerViewModel"),
            type("kotlin.jvm.functions.Function1"), type("kotlin.jvm.functions.Function1"),
        )
        override val sendClickState: Method = model.getMethod("sendClickState", clickType)
        override val clickState: Constructor<*> = try {
            clickType.getConstructor(int, string, list, bool)
        } catch (_: NoSuchMethodException) {
            clickType.getConstructor(int, string, list)
        }
        override val definitionFlows = listOf("_cardConfigBeforeFilterList", "_cardConfigList").map { model.field(it) }
        override val flowValue: Method = model.getMethod("getCardConfigList").returnType.getMethod("getValue")

        override fun newWidget(view: View, url: String?, type: Int, cardId: Int): Any =
            widget.newInstance(view, null, url, type, cardId, LOADED)

        override fun catalog(): Catalog {
            val center = type("$PACKAGE.cardcenter.viewmodel.CardCenterViewModel")
            val panel = type("$PACKAGE.cardcenter.view.CardEditPanelDialog")
            val adapter = panel.field("cardEditDialogAdapter")
            return ArgumentCatalog(
                onCreate = panel.getDeclaredMethod("onCreate", Bundle::class.java),
                children = center.getDeclaredMethod("getChildrenListAndIcon", list),
                groupList = center.getMethod("getGroupList"),
                groupData = center.getMethod("getGroupDataList"),
                model = panel.field("cardCenterViewModel"),
                adapter = adapter,
                setGroupData = adapter.type.getMethod("setGroupData", list),
            )
        }
    }
    /** Plugin 17.00.070. The original names are in the comments. */
    private class Renamed17070(loader: ClassLoader) : ColorOsPluginLayout(loader) {
        override val name = "17.00.070"
        private val model = type("kswc.Gz") // InstantCardViewModel
        private val clickType = type("kswc.vf") // ClickState
        private val flow = type("kswc.SZ") // StateFlowImpl
        private val widget = type("kswc.Jz") // InstantCardWidget
        private val widgetConstructor = widget.getDeclaredConstructor(card, string, int, int)
            .apply { isAccessible = true }
        private val widgetView = widget.field("a", View::class.java)
        private val widgetState = widget.field("f", int) // isLoadSuccess

        override val loadSingleView = loadMethod("kswc.Uy", "a") // InstantCardController
        override val modelConstructor: Constructor<*> = model.declaredConstructors.single { constructor ->
            constructor.parameterCount == 10 && constructor.parameterTypes.take(4).all { it == Context::class.java }
        }
        override val sendClickState = model.method("e", Void.TYPE, clickType)
        override val clickState: Constructor<*> = clickType.getDeclaredConstructor(int, string, list, bool)
            .apply { isAccessible = true }
        override val definitionFlows = listOf("i", "g").map { model.field(it, flow) }
        override val flowValue = flow.method("f", any)

        override fun newWidget(view: View, url: String?, type: Int, cardId: Int): Any =
            widgetConstructor.newInstance(null, url, type, cardId).also {
                widgetView.set(it, view)
                widgetState.setInt(it, LOADED)
            }

        override fun catalog(): Catalog {
            val panel = type("kswc.ld") // CardEditPanelDialog
            val readOnlyFlow = type("kswc.yR") // ReadonlyStateFlow
            val adapter = panel.field("F")
            return FlowCatalog(
                onCreate = panel.getDeclaredMethod("onCreate", Bundle::class.java),
                groups = panel.method("l", list), // CardCenterViewModel.getGroupDataList, inlined
                model = panel.field("l", model),
                flow = model.field("h", readOnlyFlow),
                adapter = adapter,
                setGroupData = adapter.type.method("i", Void.TYPE, list),
                newFlow = flow.getDeclaredConstructor(any).apply { isAccessible = true },
                newReadOnlyFlow = readOnlyFlow.declaredConstructors
                    .single { it.parameterCount == 1 && it.parameterTypes[0].isAssignableFrom(flow) }
                    .apply { isAccessible = true },
            )
        }
    }

    companion object {
        private const val PACKAGE = "com.oplus.keyguard.style.widgets"
        private const val CONTROLLER = "$PACKAGE.container.controller.InstantCardController"
        private const val LOADED = 1

        fun resolve(loader: ClassLoader): ColorOsPluginLayout {
            val named = runCatching { Class.forName(CONTROLLER, false, loader) }.isSuccess
            return if (named) Named(loader) else Renamed17070(loader)
        }
    }
}
