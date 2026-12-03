package immo.yamada

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 폰에 있는 캘린더 하나(선택 목록용). */
internal data class DeviceCalendar(val id: Long, val name: String, val account: String, val color: Int)

/**
 * 폰 캘린더(구글·네이버 등)에서 사용자가 고른 캘린더의 일정만 읽어 잠금화면 달력 위젯으로 보낸다.
 * 캘린더 읽기 권한은 Yamada 앱만 가지며, 시스템 UI는 정리된 결과만 받는다.
 */
internal object CalendarSync {
    private const val TAG = "Lockery"
    private const val CHANGE_JOB = 0x4C4F4300
    private const val DAILY_JOB = 0x4C4F4301
    private const val PAST_DAYS = 7L
    private const val FUTURE_DAYS = 120L
    private const val EVENT_LIMIT = 400
    private val worker = Executors.newSingleThreadExecutor()

    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(context: Context): List<DeviceCalendar> {
        if (!hasPermission(context)) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
        )
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, projection,
                "${CalendarContract.Calendars.VISIBLE} = 1", null,
                "${CalendarContract.Calendars.ACCOUNT_NAME}, ${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME}",
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(DeviceCalendar(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(), cursor.getInt(3)))
                    }
                }
            }.orEmpty()
        }.onFailure { Log.w(TAG, "Unable to list calendars", it) }.getOrDefault(emptyList())
    }

    fun parseIds(value: String): Set<Long> = value.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()

    fun serializeIds(ids: Set<Long>): String = ids.sorted().joinToString(",")

    /** 고른 캘린더의 일정을 "yyyy-MM-dd\t제목" 줄로 만든다. */
    fun readEvents(context: Context, ids: Set<Long>): String {
        if (ids.isEmpty() || !hasPermission(context)) return ""
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val begin = today.minusDays(PAST_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(FUTURE_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, begin)
            ContentUris.appendId(it, end)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.TITLE,
        )
        val selection = "${CalendarContract.Instances.CALENDAR_ID} IN (${ids.joinToString(",")})"
        return runCatching {
            context.contentResolver.query(uri, projection, selection, null, "${CalendarContract.Instances.BEGIN} ASC")
                ?.use { cursor ->
                    val lines = LinkedHashSet<String>()
                    while (cursor.moveToNext() && lines.size < EVENT_LIMIT) {
                        val title = CalendarDays.clean(cursor.getString(2).orEmpty())
                        if (title.isEmpty()) continue
                        // 종일 일정은 UTC 자정 기준으로 저장되어 있다.
                        val day = Instant.ofEpochMilli(cursor.getLong(0))
                            .atZone(if (cursor.getInt(1) == 1) ZoneOffset.UTC else zone).toLocalDate()
                        lines += "$day\t$title"
                    }
                    lines.joinToString("\n")
                }.orEmpty()
        }.onFailure { Log.w(TAG, "Unable to read calendar events", it) }.getOrDefault("")
    }

    /** 모든 달력 위젯의 일정을 다시 읽어 바뀐 것만 보낸다. 백그라운드에서 실행. */
    fun refresh(context: Context, done: (() -> Unit)? = null) {
        val app = context.applicationContext
        worker.execute {
            try {
                for (instance in WidgetSettings.instances(app)) {
                    if (instance.kind != WidgetKind.CALENDAR || !instance.active) continue
                    val state = WidgetSettings.read(app, instance)
                    val events = readEvents(app, parseIds(state.calendarIds))
                    if (events != state.calendarEvents) WidgetSettings.write(app, instance, state.copy(calendarEvents = events))
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Calendar refresh failed", error)
            } finally {
                runCatching { schedule(app) }
                done?.invoke()
            }
        }
    }

    /** 캘린더가 바뀔 때와 하루 한 번(날짜가 넘어가 범위가 밀릴 때) 다시 읽도록 예약. */
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val component = ComponentName(context, CalendarSyncJob::class.java)
        val needed = hasPermission(context) && WidgetSettings.instances(context).any { instance ->
            instance.kind == WidgetKind.CALENDAR && instance.active &&
                WidgetSettings.read(context, instance).calendarIds.isNotEmpty()
        }
        if (!needed) {
            scheduler.cancel(CHANGE_JOB)
            scheduler.cancel(DAILY_JOB)
            return
        }
        runCatching {
            scheduler.schedule(
                JobInfo.Builder(CHANGE_JOB, component)
                    .addTriggerContentUri(JobInfo.TriggerContentUri(
                        CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                    ))
                    .setTriggerContentUpdateDelay(TimeUnit.SECONDS.toMillis(5))
                    .setTriggerContentMaxDelay(TimeUnit.MINUTES.toMillis(2))
                    .build(),
            )
            if (scheduler.getPendingJob(DAILY_JOB) == null) {
                scheduler.schedule(
                    JobInfo.Builder(DAILY_JOB, component)
                        .setPeriodic(TimeUnit.HOURS.toMillis(12))
                        .setPersisted(true)
                        .build(),
                )
            }
        }.onFailure { Log.w(TAG, "Unable to schedule calendar refresh", it) }
    }
}

class CalendarSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        CalendarSync.refresh(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
