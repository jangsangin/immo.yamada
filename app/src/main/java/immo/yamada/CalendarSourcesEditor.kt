package immo.yamada

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 달력 위젯의 정보 출처: 국내 공휴일, 일요일 색, 폰 캘린더 선택, 내 기념일. */
@Composable
internal fun CalendarSourcesEditor(
    state: WidgetSettings.State,
    calendarPermission: Boolean,
    onRequestPermission: () -> Unit,
    onChange: (WidgetSettings.State) -> Unit,
) {
    val context = LocalContext.current
    Text(stringResource(R.string.calendar_sources), fontSize = 16.sp)
    LabeledSwitch(stringResource(R.string.calendar_korean_holidays), state.calendarHolidays) {
        onChange(state.copy(calendarHolidays = it))
    }
    LabeledSwitch(stringResource(R.string.calendar_sunday_red), state.calendarSundayRed) {
        onChange(state.copy(calendarSundayRed = it))
    }

    Text(stringResource(R.string.calendar_device_calendars), fontSize = 16.sp)
    if (!calendarPermission) {
        Text(stringResource(R.string.calendar_permission_help), fontSize = 14.sp)
        Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.calendar_permission_grant))
        }
    } else {
        val calendars by produceState(emptyList<DeviceCalendar>(), calendarPermission) {
            value = withContext(Dispatchers.IO) { CalendarSync.calendars(context) }
        }
        val selected = CalendarSync.parseIds(state.calendarIds)
        if (calendars.isEmpty()) Text(stringResource(R.string.calendar_none_found), fontSize = 14.sp)
        for (calendar in calendars) {
            val label = if (calendar.account.isEmpty() || calendar.account == calendar.name) calendar.name
            else "${calendar.name} · ${calendar.account}"
            LabeledSwitch(label, calendar.id in selected) { checked ->
                val next = if (checked) selected + calendar.id else selected - calendar.id
                onChange(state.copy(calendarIds = CalendarSync.serializeIds(next)))
            }
        }
    }

    Text(stringResource(R.string.calendar_anniversaries), fontSize = 16.sp)
    val anniversaries = CalendarDays.parseAnniversaries(state.anniversaries)
    for ((index, anniversary) in anniversaries.withIndex()) {
        val kind = stringResource(if (anniversary.lunar()) R.string.calendar_lunar else R.string.calendar_solar)
        val description = "${anniversary.title()} · $kind ${anniversary.month()}/${anniversary.day()}" +
            if (anniversary.holiday()) " · ${stringResource(R.string.calendar_mark_red)}" else ""
        val removeLabel = stringResource(R.string.remove_widget_label, anniversary.title())
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(description, Modifier.weight(1f), fontSize = 15.sp)
            Button(
                onClick = {
                    val next = anniversaries.toMutableList().also { it.removeAt(index) }
                    onChange(state.copy(anniversaries = CalendarDays.serializeAnniversaries(next)))
                },
                modifier = Modifier.semantics { contentDescription = removeLabel },
            ) { Text(stringResource(R.string.remove_widget)) }
        }
    }
    AnniversaryForm { added ->
        onChange(state.copy(anniversaries = CalendarDays.serializeAnniversaries(anniversaries + added)))
    }
}

@Composable
private fun AnniversaryForm(onAdd: (CalendarDays.Anniversary) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var month by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableStateOf("") }
    var lunar by rememberSaveable { mutableStateOf(false) }
    var red by rememberSaveable { mutableStateOf(false) }
    val monthValue = month.toIntOrNull()
    val dayValue = day.toIntOrNull()
    val valid = title.isNotBlank() && monthValue in 1..12 && dayValue in 1..(if (lunar) 30 else 31)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextField(
            value = title,
            onValueChange = { title = it.take(24) },
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.calendar_anniversary_name),
            useLabelAsPlaceholder = true,
            maxLines = 1,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(
                value = month,
                onValueChange = { month = it.filter(Char::isDigit).take(2) },
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.calendar_month),
                useLabelAsPlaceholder = true,
                maxLines = 1,
            )
            TextField(
                value = day,
                onValueChange = { day = it.filter(Char::isDigit).take(2) },
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.calendar_day),
                useLabelAsPlaceholder = true,
                maxLines = 1,
            )
        }
        LabeledSwitch(stringResource(R.string.calendar_lunar_date), lunar) { lunar = it }
        LabeledSwitch(stringResource(R.string.calendar_mark_red), red) { red = it }
        Button(
            onClick = {
                onAdd(CalendarDays.Anniversary(CalendarDays.clean(title), monthValue!!, dayValue!!, lunar, red))
                title = ""
                month = ""
                day = ""
                lunar = false
                red = false
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = valid,
        ) { Text(stringResource(R.string.calendar_add_anniversary)) }
    }
}

@Composable
private fun LabeledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}
