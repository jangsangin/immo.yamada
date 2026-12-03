package immo.yamada

internal data class WidgetInstance(val kind: WidgetKind, val number: Int = 1, val active: Boolean = true) {
    val type: Int
        get() = if (number == 1) kind.type else DUPLICATE_BASE + (number - 2) * STRIDE + (kind.type - FIRST_TYPE)

    val url: String
        get() = if (number == 1) kind.url else "${kind.url}/$number"

    fun label(base: String): String = if (number == 1) base else "$base $number"

    companion object {
        private const val FIRST_TYPE = 0x4C4F434B
        private const val DUPLICATE_BASE = 0x4D100000
        private const val STRIDE = 16
        const val MAX_NUMBER = (Int.MAX_VALUE - DUPLICATE_BASE - STRIDE) / STRIDE + 2

        fun fromType(type: Int): WidgetInstance? {
            if (type < DUPLICATE_BASE) return WidgetKind.entries.firstOrNull { it.type == type }?.let { WidgetInstance(it) }
            val offset = type - DUPLICATE_BASE
            val number = offset / STRIDE + 2
            if (number > MAX_NUMBER) return null
            return WidgetKind.entries.firstOrNull { it.type == FIRST_TYPE + offset % STRIDE }
                ?.let { WidgetInstance(it, number) }
        }
    }
}
