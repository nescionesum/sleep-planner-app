package io.github.nescionesum.sleepplanner

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Bg = Color(Palette.BG)
private val CardC = Color(Palette.CARD)
private val Card2 = Color(Palette.CARD2)
private val TextC = Color(Palette.TEXT)
private val Dim = Color(Palette.DIM)
private val SleepC = Color(Palette.SLEEP)
private val ShiftC = Color(Palette.SHIFT)
private val NightC = Color(Palette.NIGHT)
private val NapC = Color(Palette.NAP)
private val CafC = Color(Palette.CAFFEINE)
private val Warn = Color(Palette.WARN)
private val Good = Color(Palette.GOOD)

@Composable
fun SleepTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = SleepC,
        onPrimary = Color(0xFF0E1530),
        background = Bg,
        onBackground = TextC,
        surface = Bg,
        onSurface = TextC,
        surfaceVariant = Card2,
        onSurfaceVariant = Dim,
        outline = Color(0xFF3A4454),
    )) {
        Surface(Modifier.fillMaxSize(), color = Bg, contentColor = TextC) { content() }
    }
}

class MainActivity : ComponentActivity() {
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { SleepTheme { Root() } }
    }

    @Composable
    private fun Root() {
        var settings by remember { mutableStateOf(Prefs(this).token.isBlank()) }
        if (settings) SettingsScreen { settings = false } else HomeScreen { settings = true }
    }

    // ---------------- home ----------------

    @Composable
    private fun HomeScreen(openSettings: () -> Unit) {
        val scope = rememberCoroutineScope()
        var plan by remember { mutableStateOf(PlanRepo.cached(this)) }
        var busy by remember { mutableStateOf(false) }
        var err by remember { mutableStateOf(Prefs(this).lastError) }
        var now by remember { mutableStateOf(Instant.now()) }
        var tick by remember { mutableStateOf(0) }
        var pending by remember { mutableStateOf(false) }
        fun refresh(fresh: Boolean) {
            if (busy) { pending = true; return }
            busy = true
            scope.launch {
                do {
                    pending = false
                    err = withContext(Dispatchers.IO) { PlanRepo.refresh(this@MainActivity, fresh) }
                    plan = PlanRepo.cached(this@MainActivity)
                } while (pending)
                busy = false
            }
        }
        LaunchedEffect(Unit) { refresh(false) }
        LaunchedEffect(Unit) { while (true) { delay(30_000); now = Instant.now() } }
        val onDayChange: (Boolean) -> Unit = { leadChanged ->
            tick++
            // the alarm moves right away; the server is only needed for the new bedtime
            plan = PlanRepo.cached(this@MainActivity)
            plan?.let { Scheduler.reschedule(this@MainActivity, it) }
            runCatching { ShiftWidget.updateAll(this@MainActivity) }
            if (leadChanged) refresh(false)
        }

        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, MMM d")),
                        color = Dim, fontSize = 13.sp)
                    Text("Sleep plan", fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                }
                Pill(if (busy) "Updating" else "Refresh") { refresh(true) }
                Spacer(Modifier.width(8.dp))
                Pill("Settings", onClick = openSettings)
            }

            val p = plan
            if (p == null) {
                Panel {
                    Text("No plan yet", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Connect to the VPN and tap Refresh. The first pull can take a minute.", color = Dim)
                    err?.let { Text(it, color = Warn, fontSize = 13.sp) }
                }
            } else {
                val next = p.sleeps.firstOrNull { (it.sleepEnd ?: it.wake ?: it.bedtime ?: now).isAfter(now) }
                // Up already, but today's shift alarm has not rung yet
                p.sleeps.firstOrNull { it !== next && it.sleepEnd?.isAfter(now) == false && it.wake?.isAfter(now) == true }
                    ?.let { Panel { Kicker("TODAY'S ALARM"); DayControls(it, tick, onDayChange) } }
                Hero(p, next, now, tick, onDayChange)
                ShiftCard(p, now)
                p.preshift.firstOrNull { it.shiftStart.isAfter(now) && it.lines.size > 1 }?.let { PreshiftCard(it) }
                p.recovery?.let { RecoveryCard(it) }
                WeekCard(p, next, now, tick, onDayChange)
                StatusFooter(p, err)
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    @Composable
    private fun Hero(p: Plan, s: Sleep?, now: Instant, tick: Int, onDayChange: (Boolean) -> Unit) {
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF283462), Color(0xFF1A2036), CardC)))
                .padding(20.dp)
        ) {
            val bed = s?.bedtime
            if (s == null || bed == null) {
                Column {
                    Kicker("NEXT SLEEP")
                    Text(s?.error ?: "No bedtime in the plan", fontSize = 20.sp)
                    if (s != null) {
                        Text(wakeDay(s), color = Color(0xFFB9C3D6), fontSize = 14.sp)
                        DayControls(s, tick, onDayChange)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Kicker(if (s.kind == "post_night") "AFTER NIGHT SHIFT · IN BED BY" else "IN BED BY")
                    Text(Fmt.time(bed), fontSize = 52.sp, fontWeight = FontWeight.Light, color = Color.White,
                        lineHeight = 56.sp)
                    val sub = buildString {
                        append(Fmt.day(bed))
                        if (s.expectedH != null) append("  ·  ~${Fmt.dur(s.expectedH)} sleep")
                        if (s.needH != null) append(" of ${Fmt.dur(s.needH)} need")
                    }
                    Text(sub, color = Color(0xFFB9C3D6), fontSize = 14.sp)

                    val warns = buildList {
                        if (s.noSleepPossible) add("No sleep possible before wake")
                        else if (s.under6) add("Under 6h possible")
                        if (p.garminStale) add("Garmin data stale")
                    }
                    if (warns.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        warns.forEach { Chip(it, Warn) }
                    }

                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val pr = Prefs(this@MainActivity)
                        val alarm = tick >= 0 && Scheduler.alarmFor(pr, s)
                        if (s.sleepEnd != null) Stat("WAKE", "~" + Fmt.time(s.sleepEnd),
                            if (alarm) "alarm ${Fmt.time(s.wake)}" else "no alarm", TextC)
                        else Stat("WAKE", (if (s.wakeKind == "fixed") "" else "~") + Fmt.time(s.wake),
                            if (alarm) "alarm set" else "no alarm", TextC)
                        val caf = s.caffeineCutoff
                        Stat("CAFFEINE", Fmt.time(caf),
                            if (caf != null && caf.isBefore(now)) "cut off now" else "last cup", CafC)
                        Stat("LATEST", s.latest?.let { Fmt.time(it) } ?: "none", "for 6h sleep", Dim)
                    }
                    if (s.wakeReason.isNotBlank()) Text("Alarm based on: ${s.wakeReason}", color = Dim, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    DayControls(s, tick, onDayChange)

                    Spacer(Modifier.height(8.dp))
                    TimelineView(p, now)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Legend("Sleep", SleepC); Legend("Shift", ShiftC); Legend("Night", NightC)
                        Legend("Nap", NapC); Legend("Caffeine", CafC)
                    }
                    s.changes.forEach { Text(it, color = Dim, fontSize = 12.sp) }
                }
            }
        }
    }

    private fun wakeDay(s: Sleep): String = runCatching {
        LocalDate.parse(s.wakeDate).format(DateTimeFormatter.ofPattern("EEEE, MMM d"))
    }.getOrDefault(s.wakeDate)

    @Composable
    private fun TimelineView(p: Plan, now: Instant) {
        val density = LocalDensity.current.density
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val w = constraints.maxWidth
            val bmp = remember(p, w, now.epochSecond / 60) { Timeline.render(p, w, density, now) }
            Image(bmp.asImageBitmap(), "Next 24 hours")
        }
    }

    @Composable
    private fun ShiftCard(p: Plan, now: Instant) {
        val active = p.shifts.firstOrNull { !it.start.isAfter(now) && it.end.isAfter(now) }
        val sh = active ?: p.shifts.firstOrNull { it.start.isAfter(now) } ?: return
        val color = if (sh.night) NightC else ShiftC
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Kicker(if (active != null) "ON SHIFT" else "NEXT SHIFT")
                    Text(sh.label, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("${Fmt.dayTime(sh.start)} to ${Fmt.time(sh.end)}", color = Dim, fontSize = 13.sp)
                }
                val txt = if (active != null) Fmt.countdown(sh.end, now).removePrefix("in ") + " left"
                else Fmt.countdown(sh.start, now)
                Text(txt, color = color, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            p.naps.firstOrNull { it.shiftStart == sh.start }?.let {
                Spacer(Modifier.height(6.dp))
                Chip("Nap ${Fmt.time(it.windowStart)} to ${Fmt.time(it.windowEnd)}", NapC)
            }
            Coworkers(sh)
        }
    }

    @Composable
    private fun Coworkers(sh: Shift) {
        if (sh.coworkers.isEmpty()) return
        // you, in start-time order with everyone else (added here if an older plan lacks you)
        val people = (if (sh.coworkers.any { it.self }) sh.coworkers
            else sh.coworkers + Coworker("You", sh.label, sh.site, sh.start, sh.end, 0, true))
            .sortedWith(compareBy({ it.start }, { !it.self }))
        Spacer(Modifier.height(10.dp))
        Kicker("WORKING WITH")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            people.forEach { c ->
                val night = c.end.epochSecond - c.start.epochSecond >= 9 * 3600 &&
                    c.start.atZone(ZoneId.systemDefault()).hour >= 18
                val col = when {
                    c.self -> if (sh.night) NightC else ShiftC
                    night -> NightC
                    else -> Dim
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(if (c.self) 8.dp else 6.dp).clip(CircleShape).background(col))
                    Spacer(Modifier.width(10.dp))
                    Text(c.name, fontSize = 15.sp, modifier = Modifier.weight(1f),
                        fontWeight = if (c.self) FontWeight.Bold else FontWeight.Normal,
                        color = if (c.self) Color.White else TextC)
                    Text(c.label, color = if (c.self) TextC else Dim, fontSize = 13.sp,
                        fontWeight = if (c.self) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }

    @Composable
    private fun PreshiftCard(x: Preshift) {
        Panel {
            Kicker("PRE-SHIFT SUMMARY")
            Text(x.lines.first(), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            x.lines.drop(1).forEach { Text(it, fontSize = 13.sp, color = Color(0xFFC3CBD8)) }
        }
    }

    @Composable
    private fun RecoveryCard(r: Recovery) {
        Panel {
            Kicker("RECOVERY")
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val score = r.lastScore?.let { sc -> "score $sc" + (r.lastScoreClass?.let { c -> " · $c" } ?: "") }
                Stat("LAST NIGHT", Fmt.dur(r.lastSleepH), score ?: "no data", TextC)
                Stat("SLEEP DEBT", Fmt.dur(r.debtH), "14 days", if ((r.debtH ?: 0.0) >= 3.0) Warn else TextC)
                Stat("RESTING HR", r.rhr?.let { "${it.toInt()}" } ?: "none", "bpm", TextC)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Kicker("HRV, LAST 14 NIGHTS")
                    val lo = r.hrvBaseLo; val hi = r.hrvBaseHi
                    Text(buildString {
                        append(r.hrv?.let { "${it.toInt()} ms" } ?: "none")
                        if (lo != null && hi != null) append("   baseline ${lo.toInt()} to ${hi.toInt()}")
                    }, fontSize = 15.sp)
                }
                r.hrvStatus?.let {
                    Chip(it.lowercase().replaceFirstChar { c -> c.uppercase() },
                        if (it.equals("BALANCED", ignoreCase = true)) Good else Warn)
                }
            }
            Spacer(Modifier.height(6.dp))
            Sparkline(r.series.map { it.hrv }, r.hrvBaseLo, r.hrvBaseHi, SleepC)
            Spacer(Modifier.height(10.dp))
            Kicker("SLEEP, LAST 14 NIGHTS")
            Spacer(Modifier.height(4.dp))
            Bars(r.series.map { it.sleepH }, r.needH)
        }
    }

    @Composable
    private fun Sparkline(vals: List<Double?>, lo: Double?, hi: Double?, color: Color) {
        val pts = vals.mapIndexedNotNull { i, v -> v?.let { i to it } }
        if (pts.size < 2) {
            Text("Not enough data", color = Dim, fontSize = 12.sp)
            return
        }
        val all = pts.map { it.second } + listOfNotNull(lo, hi)
        val mn = all.min() - 2.0
        val mx = all.max() + 2.0
        val n = vals.size
        Canvas(Modifier.fillMaxWidth().height(48.dp)) {
            fun y(v: Double): Float = (size.height * (1.0 - (v - mn) / (mx - mn))).toFloat()
            fun x(i: Int): Float = size.width * i / (n - 1).coerceAtLeast(1)
            if (lo != null && hi != null) {
                drawRect(Color(0x1AFFFFFF), Offset(0f, y(hi)), Size(size.width, y(lo) - y(hi)))
            }
            val path = Path()
            pts.forEachIndexed { k, (i, v) ->
                if (k == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v))
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
            val (li, lv) = pts.last()
            drawCircle(Color.White, 3.5.dp.toPx(), Offset(x(li), y(lv)))
        }
    }

    @Composable
    private fun Bars(vals: List<Double?>, need: Double?) {
        val mx = (vals.filterNotNull() + listOfNotNull(need, 9.0)).max()
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val n = vals.size.coerceAtLeast(1)
            val slot = size.width / n
            val bw = slot * 0.62f
            vals.forEachIndexed { i, v ->
                val h = if (v == null) 2.dp.toPx() else (size.height * (v / mx)).toFloat()
                val c = when {
                    v == null -> Color(0x33FFFFFF)
                    need != null && v < need - 1.0 -> Warn
                    else -> SleepC
                }
                drawRoundRect(c, Offset(i * slot + (slot - bw) / 2, size.height - h), Size(bw, h),
                    CornerRadius(3.dp.toPx()))
            }
            if (need != null) {
                val y = (size.height * (1.0 - need / mx)).toFloat()
                drawLine(Color(0x66FFFFFF), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
        }
    }

    @Composable
    private fun WeekCard(p: Plan, next: Sleep?, now: Instant, tick: Int, onDayChange: (Boolean) -> Unit) {
        val rows = p.sleeps.filter {
            it !== next && (it.bedtime?.isAfter(now) ?: (it.wakeDate > LocalDate.now().toString()))
        }
        if (rows.isEmpty()) return
        val zone = ZoneId.systemDefault()
        var open by remember { mutableStateOf<String?>(null) }
        val pr = Prefs(this@MainActivity)
        Panel {
            Kicker("WEEK AHEAD · TAP A DAY TO ADJUST")
            rows.forEach { s ->
                val wd = runCatching { LocalDate.parse(s.wakeDate) }.getOrNull()
                val shift = p.shifts.firstOrNull { it.start.atZone(zone).toLocalDate() == wd }
                val alarm = tick >= 0 && Scheduler.alarmFor(pr, s)
                val custom = s.wakeDate in pr.leadOverrides || s.wakeDate in pr.dayAlarms || s.wakeDate in pr.noAlarmDates ||
                    s.wakeDate in pr.forceAlarmDates
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .clickable { open = if (open == s.wakeDate) null else s.wakeDate }
                    .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(56.dp)) {
                        Text(wd?.format(DateTimeFormatter.ofPattern("EEE")) ?: "", fontWeight = FontWeight.SemiBold)
                        Text(wd?.format(DateTimeFormatter.ofPattern("MMM d")) ?: "", color = Dim, fontSize = 11.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        if (s.bedtime == null) Text("No bedtime yet", fontSize = 15.sp)
                        else Text("${Fmt.time(s.bedtime)}  to  " +
                            (if (s.sleepEnd == null && s.wakeKind == "fixed") "" else "~") + Fmt.time(s.sleepEnd ?: s.wake),
                            fontSize = 15.sp)
                        Text((if (s.bedtime == null) "no sleep data" else Fmt.dur(s.expectedH)) + (if (s.under6) " · under 6h" else "") +
                            (if (!alarm) " · no alarm"
                                else " · alarm ${Fmt.time(s.wake)}") + (if (custom) " · custom" else ""),
                            color = if (s.under6) Warn else Dim, fontSize = 12.sp)
                    }
                    if (shift != null) Chip(shift.label, if (shift.night) NightC else ShiftC)
                    else Chip("Off", Dim)
                }
                if (open == s.wakeDate) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0x14FFFFFF))
                        .padding(12.dp)) {
                        DayControls(s, tick, onDayChange)
                        if (shift != null) Coworkers(shift)
                    }
                }
            }
        }
    }

    @Composable
    private fun StatusFooter(p: Plan, err: String?) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val last = Prefs(this@MainActivity).lastFetchMs
            if (last > 0) Text("Updated ${ago(Instant.ofEpochMilli(last))}", color = Dim, fontSize = 12.sp)
            p.garminSync?.let {
                Text("Garmin synced ${Fmt.dayTime(it)}", color = if (p.garminStale) Warn else Dim, fontSize = 12.sp)
            }
            p.coverageEnd?.let { Text("Schedule covers through $it", color = Dim, fontSize = 12.sp) }
            err?.let { Text("Last refresh: $it", color = Warn, fontSize = 12.sp) }
            p.errors.forEach { Text(it, color = Warn, fontSize = 12.sp) }
        }
    }

    /** Alarm for one day: a shift day follows the shift, a day off is silent until a time is set. */
    @Composable
    private fun DayControls(s: Sleep, tick: Int, onChange: (Boolean) -> Unit) {
        val pr = Prefs(this@MainActivity)
        val d = s.wakeDate
        val own = if (tick >= 0) pr.dayAlarms[d] else null
        val override = if (tick >= 0) pr.leadOverrides[d] else null
        val shiftDay = s.shiftAlarm != null
        val on = tick >= 0 && Scheduler.alarmFor(pr, s)
        fun setOwn(m: Int) {
            pr.noAlarmDates = pr.noAlarmDates - d
            pr.setDayAlarm(d, m)
            onChange(true)
        }
        // starting point for a day off: 7:00 on school days, else the expected wake
        val est = s.wake?.takeIf { !s.schoolDay }?.atZone(ZoneId.systemDefault())?.let { it.hour * 60 + it.minute }
        val start = own ?: if (shiftDay) s.shiftAlarm!!.atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
            else est?.let { it / 5 * 5 } ?: (7 * 60)
        fun pick() = TimePickerDialog(this@MainActivity, { _, h, m -> setOwn(h * 60 + m) },
            start / 60, start % 60, android.text.format.DateFormat.is24HourFormat(this@MainActivity)).show()

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (on) "Alarm ${Fmt.time(s.wake)}" else "No alarm", fontSize = 14.sp)
                    val note = when {
                        !pr.alarmOn -> "alarms are off in Settings"
                        d in pr.noAlarmDates -> "turned off for this day"
                        own != null && shiftDay -> "your time, instead of ${Fmt.time(s.shiftAlarm)}"
                        own != null -> "your time"
                        shiftDay -> "automatic, before your shift"
                        on -> "at your expected wake time"
                        else -> "day off, turn on to set one"
                    }
                    Text(note, color = Dim, fontSize = 11.sp)
                }
                Switch(checked = on, enabled = pr.alarmOn, onCheckedChange = { want ->
                    pr.noAlarmDates = pr.noAlarmDates - d
                    pr.forceAlarmDates = pr.forceAlarmDates - d
                    val auto = Scheduler.autoAlarm(pr, s)
                    when {
                        want && !shiftDay && !auto -> setOwn(start)
                        want -> onChange(false)
                        else -> {
                            if (!shiftDay) pr.setDayAlarm(d, null)
                            if (auto) pr.noAlarmDates = pr.noAlarmDates + d
                            onChange(!shiftDay)
                        }
                    }
                }, colors = SwitchDefaults.colors(checkedTrackColor = SleepC, checkedThumbColor = Color(0xFF0E1530)))
            }
            if (on && own != null) Stepper("Alarm time", "", Fmt.time(s.wake)) { setOwn(own + it) }
            else if (on && shiftDay) {
                val lead = override ?: pr.wakeLeadMin
                Stepper("Alarm before shift",
                    if (override != null) "this day only · default ${pr.wakeLeadMin} min" else "default", "$lead min") {
                    pr.setLeadOverride(d, (lead + it).coerceIn(15, 240)); onChange(true)
                }
            }
            if (on) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Pick a time") { pick() }
                if (shiftDay && (own != null || override != null)) Pill("Reset to default") {
                    pr.setDayAlarm(d, null); pr.setLeadOverride(d, null); onChange(true)
                }
            }
            val shiftStart = s.shiftAlarm?.plusSeconds((s.leadMin ?: 0) * 60L)
            if (on && shiftStart != null && s.wake?.isBefore(shiftStart) == false)
                Text("This alarm is after your shift starts", color = Warn, fontSize = 12.sp)
            if (s.bedtimePending && s.bedtime != null)
                Text("Alarm saved. Bedtime updates once the server is reached.", color = Dim, fontSize = 11.sp)
        }
    }

    @Composable
    private fun Stepper(label: String, sub: String, value: String, step: (Int) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 14.sp)
                if (sub.isNotEmpty()) Text(sub, color = Dim, fontSize = 11.sp)
            }
            Pill("−5") { step(-5) }
            Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp))
            Pill("+5") { step(5) }
        }
    }

    // ---------------- building blocks ----------------

    @Composable
    private fun Panel(content: @Composable () -> Unit) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardC).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { content() }
    }

    @Composable
    private fun Kicker(t: String) {
        Text(t, color = Dim, fontSize = 11.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
    }

    @Composable
    private fun RowScope.Stat(label: String, value: String, sub: String, color: Color) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Color(0x14FFFFFF)).padding(12.dp)) {
            Kicker(label)
            Text(value, color = color, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Dim, fontSize = 11.sp)
        }
    }

    @Composable
    private fun Chip(t: String, c: Color) {
        Text(t, color = c, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.14f))
                .padding(horizontal = 10.dp, vertical = 4.dp))
    }

    @Composable
    private fun Legend(t: String, c: Color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(4.dp))
            Text(t, color = Dim, fontSize = 11.sp)
        }
    }

    @Composable
    private fun Pill(t: String, onClick: () -> Unit) {
        Text(t, color = TextC, fontSize = 13.sp,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Card2).clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp))
    }

    // ---------------- settings ----------------

    @Composable
    private fun SettingsScreen(done: () -> Unit) {
        val pr = remember { Prefs(this) }
        var url by remember { mutableStateOf(pr.serverUrl) }
        var token by remember { mutableStateOf(pr.token) }
        var lead by remember { mutableStateOf(pr.bedLeadMin.toString()) }
        var snooze by remember { mutableStateOf(pr.snoozeMin.toString()) }
        var wakeLead by remember { mutableStateOf(pr.wakeLeadMin.toString()) }
        var tested by remember { mutableStateOf(false) }
        fun save() {
            pr.serverUrl = url
            pr.token = token
            pr.bedLeadMin = lead.toIntOrNull() ?: 90
            pr.snoozeMin = snooze.toIntOrNull() ?: 9
            val oldLead = pr.wakeLeadMin
            pr.wakeLeadMin = wakeLead.toIntOrNull() ?: 75
            PlanRepo.cached(this@MainActivity)?.let { Scheduler.reschedule(this@MainActivity, it) }
            if (pr.wakeLeadMin != oldLead) {
                val app = applicationContext
                Thread { PlanRepo.refresh(app, true) }.start()
            }
            runCatching { ShiftWidget.updateAll(this@MainActivity) }
        }
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (pr.token.isNotBlank()) {
                    Pill("Cancel", onClick = done)
                    Spacer(Modifier.width(8.dp))
                }
                Pill("Save") { save(); done() }
            }

            Panel {
                Kicker("CONNECTION")
                OutlinedTextField(url, { url = it }, label = { Text("Plan server") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(token, { token = it }, label = { Text("Token from the Hermes host") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth())
            }

            Panel {
                Kicker("WAKE ALARM")
                ToggleRow("Wake alarm", "Rings through Do Not Disturb", pr.alarmOn) { pr.alarmOn = it }
                ToggleRow("Automatic alarm on days off", "At your expected wake time", pr.alarmFlexible) { pr.alarmFlexible = it }
                ToggleRow("Not on weekends", "Weekend alarms only for shifts or if you set one", pr.weekendShiftOnly) {
                    pr.weekendShiftOnly = it
                }
                NumberField("Alarm before a shift, minutes (15 to 240)", wakeLead) { wakeLead = it }
                Text("Default for every shift. To change one day or set an alarm on a day off, tap the day on the main screen.",
                    color = Dim, fontSize = 12.sp)
                NumberField("Snooze, minutes", snooze) { snooze = it }
                Spacer(Modifier.height(6.dp))
                Pill(if (tested) "Test alarm set, rings in 10 s" else "Test alarm in 10 s") {
                    val e = Event("snooze-test", Instant.now().plusSeconds(10), true, "Wake up", "Test alarm", App.CH_ALARM)
                    Scheduler.schedule(this@MainActivity, getSystemService(AlarmManager::class.java), e)
                    tested = true
                }
            }

            Panel {
                Kicker("NOTIFICATIONS")
                ToggleRow("Caffeine cutoff", "8 h before bedtime", pr.notifyCaffeine) { pr.notifyCaffeine = it }
                ToggleRow("Bedtime notice", "Re-sent if bedtime moves 30+ min", pr.notifyBedtime) { pr.notifyBedtime = it }
                NumberField("Bedtime notice, minutes before", lead) { lead = it }
                ToggleRow("Lights off", "At bedtime", pr.notifyLights) { pr.notifyLights = it }
                ToggleRow("Nap", "Before the first night of a run", pr.notifyNap) { pr.notifyNap = it }
                ToggleRow("Pre-shift summary", "30 min before each shift", pr.notifyPreshift) { pr.notifyPreshift = it }
            }

            Panel {
                Kicker("PERMISSIONS")
                Permissions()
            }
            Text("Home-screen widget: long-press the home screen, Widgets, Sleep Planner, Shift and sleep.",
                color = Dim, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
        }
    }

    @Composable
    private fun ToggleRow(label: String, sub: String, initial: Boolean, set: (Boolean) -> Unit) {
        var v by remember { mutableStateOf(initial) }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 16.sp)
                Text(sub, color = Dim, fontSize = 12.sp)
            }
            Switch(checked = v, onCheckedChange = { v = it; set(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = SleepC, checkedThumbColor = Color(0xFF0E1530)))
        }
    }

    @Composable
    private fun NumberField(label: String, value: String, set: (String) -> Unit) {
        OutlinedTextField(value, { set(it.filter(Char::isDigit).take(3)) }, label = { Text(label) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    }

    @Composable
    private fun Permissions() {
        val nm = getSystemService(NotificationManager::class.java)
        val fsi = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
        val notif = nm.areNotificationsEnabled()
        if (!notif) PermRow("Notifications are off") {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        if (!fsi) PermRow("Full-screen alarm not allowed") {
            if (Build.VERSION.SDK_INT >= 34) startActivity(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
        }
        if (notif && fsi) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Good))
            Spacer(Modifier.width(8.dp))
            Text("All set. The alarm uses the alarm stream.", color = Dim, fontSize = 13.sp)
        }
    }

    @Composable
    private fun PermRow(text: String, fix: () -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Warn, modifier = Modifier.weight(1f))
            Pill("Fix", onClick = fix)
        }
    }

    private fun ago(i: Instant): String {
        val m = Duration.between(i, Instant.now()).toMinutes()
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 1440 -> "${m / 60}h ${m % 60}m ago"
            else -> Fmt.dayTime(i)
        }
    }
}
