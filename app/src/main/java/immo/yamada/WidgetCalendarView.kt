package immo.yamada

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import kotlin.math.min

internal class WidgetCalendarView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ptSerif by lazy {
        runCatching {
            val assets = if (context.packageName == "immo.yamada") context.assets
            else context.createPackageContext("immo.yamada", 0).assets
            Typeface.createFromAsset(assets, "fonts/PTSerif-Bold.ttf")
        }.getOrElse { Typeface.create("serif", Typeface.BOLD) }
    }
    private val capsule = RectF()
    private var registered = false
    private val dateChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = invalidate()
    }

    var font = CalendarFont.SERIF
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var holidays = true
    private var sundayRed = true
    private var anniversaries = ""
    private var events = ""
    private var marksFrom: LocalDate? = null
    private var marks: Map<LocalDate, List<CalendarDays.Entry>> = emptyMap()
    private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** 정보 출처: 내장 국내 공휴일, 일요일 빨간색, 내 기념일, 폰 캘린더 일정(앱이 미리 정리한 값). */
    fun setSources(holidays: Boolean, sundayRed: Boolean, anniversaries: String, events: String) {
        if (this.holidays == holidays && this.sundayRed == sundayRed
            && this.anniversaries == anniversaries && this.events == events) return
        this.holidays = holidays
        this.sundayRed = sundayRed
        this.anniversaries = anniversaries
        this.events = events
        marksFrom = null
        invalidate()
    }

    private fun marksFor(start: LocalDate): Map<LocalDate, List<CalendarDays.Entry>> {
        if (marksFrom != start) {
            marks = runCatching {
                CalendarDays.collect(
                    start, start.plusDays(INFO_DAYS), holidays, CalendarDays.parseAnniversaries(anniversaries),
                    CalendarDays.parseEvents(events), DangiLunar.INSTANCE,
                )
            }.getOrElse { emptyMap() }
            marksFrom = start
        }
        return marks
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val today = LocalDate.now()
        val start = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val locale = resources.configuration.locales[0]
        val marks = marksFor(start)
        val upcoming = marks.entries.filter { !it.key.isBefore(today) }.take(3)
        val info = upcoming.joinToString("  ·  ") { (day, entries) ->
            "${day.monthValue}/${day.dayOfMonth} ${entries.joinToString(", ") { it.title() }}"
        }
        // 다음 일정 줄이 있으면 달력을 조금 줄여 한 줄을 더 둔다.
        val rows = if (info.isEmpty()) 4f else 4.85f
        val rowStep = min(height / (rows + .76f), width * .8f / 7f)
        val columnStep = min(rowStep * 1.43f, width * .9f / 7f)
        val left = (width - 7 * columnStep) / 2f
        val top = (height - rows * rowStep) / 2f
        paint.textSize = rowStep * .73f
        paint.typeface = if (font == CalendarFont.SERIF) ptSerif else Typeface.DEFAULT_BOLD
        val offset = -(paint.ascent() + paint.descent()) / 2f
        for (column in 0..6) {
            val x = left + columnStep * (column + .5f)
            val weekday = DayOfWeek.of(column + 1)
            paint.color = if (sundayRed && weekday == DayOfWeek.SUNDAY) HOLIDAY else Color.WHITE
            canvas.drawText(weekday.getDisplayName(TextStyle.NARROW_STANDALONE, locale), x, top + .5f * rowStep + offset, paint)
            for (week in 0..2) {
                val day = start.plusDays((week * 7 + column).toLong())
                val y = top + (week + 1.5f) * rowStep
                val entries = marks[day].orEmpty()
                val red = entries.any { it.holiday() } || sundayRed && day.dayOfWeek == DayOfWeek.SUNDAY
                if (day == today) {
                    val halfWidth = columnStep * .41f
                    val halfHeight = rowStep * .4f
                    capsule.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
                    paint.color = Color.WHITE
                    canvas.drawRoundRect(capsule, halfHeight, halfHeight, paint)
                    paint.color = if (red) HOLIDAY_ON_WHITE else 0xFF252925.toInt()
                } else {
                    val base = if (red) HOLIDAY else Color.WHITE
                    paint.color = if (day.isBefore(today)) (base and 0x00FFFFFF) or 0x80000000.toInt() else base
                }
                canvas.drawText(day.dayOfMonth.toString(), x, y + offset, paint)
                // 기념일·일정이 있는 날은 숫자 아래 작은 점
                if (entries.any { !it.holiday() } && day != today) {
                    paint.color = if (day.isBefore(today)) 0x80FFFFFF.toInt() else Color.WHITE
                    canvas.drawCircle(x, y + rowStep * .43f, rowStep * .06f, paint)
                }
            }
        }
        if (info.isNotEmpty()) {
            infoPaint.textSize = rowStep * .5f
            infoPaint.typeface = Typeface.DEFAULT
            infoPaint.color = 0xD9FFFFFF.toInt()
            val line = TextUtils.ellipsize(info, TextPaint(infoPaint), width * .92f, TextUtils.TruncateAt.END).toString()
            val infoOffset = -(infoPaint.ascent() + infoPaint.descent()) / 2f
            canvas.drawText(line, width / 2f, top + 4.35f * rowStep + infoOffset, infoPaint)
        }
    }

    fun formattedDate(): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
        .withLocale(resources.configuration.locales[0]).format(LocalDate.now())

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registered = runCatching {
            context.registerReceiver(dateChanged, IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_LOCALE_CHANGED)
            }, Context.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }

    override fun onDetachedFromWindow() {
        if (registered) {
            context.unregisterReceiver(dateChanged)
            registered = false
        }
        super.onDetachedFromWindow()
    }

    private companion object {
        const val INFO_DAYS = 45L
        const val HOLIDAY = 0xFFFF7B72.toInt()
        const val HOLIDAY_ON_WHITE = 0xFFD8342C.toInt()
    }
}
