package io.github.nescionesum.sleepplanner

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

private val Dim = Color(0xFF9AA7B8)
private val Warn = Color(0xFFE8B04A)

@Composable
fun SleepTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF8FB4FF),
        background = Color(0xFF101418),
        onBackground = Color(0xFFE6EAF0),
        surface = Color(0xFF101418),
        onSurface = Color(0xFFE6EAF0),
        surfaceVariant = Color(0xFF1B2230),
        onSurfaceVariant = Color(0xFFE6EAF0),
    )) {
        // Surface sets the default text color; without it Text falls back to black
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) { content() }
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

    @Composable
    private fun HomeScreen(openSettings: () -> Unit) {
        val scope = rememberCoroutineScope()
        var plan by remember { mutableStateOf(PlanRepo.cached(this)) }
        var busy by remember { mutableStateOf(false) }
        var err by remember { mutableStateOf(Prefs(this).lastError) }
        fun refresh(fresh: Boolean) {
            busy = true
            scope.launch {
                err = withContext(Dispatchers.IO) { PlanRepo.refresh(this@MainActivity, fresh) }
                plan = PlanRepo.cached(this@MainActivity)
                busy = false
            }
        }
        LaunchedEffect(Unit) { refresh(false) }

        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Sleep Planner", fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { refresh(true) }, enabled = !busy) { Text(if (busy) "Updating" else "Refresh") }
                TextButton(onClick = openSettings) { Text("Settings") }
            }
            val p = plan
            Status(p, err)
            if (p == null) {
                Text("No plan yet. Connect to the VPN and tap Refresh.", color = Dim)
                return@Column
            }
            val now = Instant.now()
            val next = p.sleeps.firstOrNull { (it.wake ?: it.bedtime ?: now).isAfter(now) }
            next?.let { NextSleep(it) }
            p.preshift.firstOrNull { it.shiftStart.isAfter(now) }?.let { x ->
                Section("Pre-shift summary") { x.lines.forEach { Text(it, fontSize = 13.sp) } }
            }
            val later = p.sleeps.filter { it !== next && (it.bedtime ?: now).isAfter(now) }
            if (later.isNotEmpty()) Section("Coming up (provisional)") {
                later.forEach { s ->
                    Text("${Fmt.day(s.wake)}: bed ${Fmt.dayTime(s.bedtime)}, wake " +
                        (if (s.wakeKind == "fixed") "" else "~") + Fmt.time(s.wake) +
                        (if (s.under6) "  ·  under 6h" else ""), fontSize = 14.sp)
                }
            }
            val shifts = p.shifts.filter { it.end.isAfter(now) }
            if (shifts.isNotEmpty()) Section("Shifts") {
                shifts.forEach { sh ->
                    Text("${Fmt.dayTime(sh.start)} to ${Fmt.time(sh.end)}  ${sh.label}", fontSize = 14.sp)
                    p.naps.firstOrNull { it.shiftStart == sh.start }?.let {
                        Text("   nap ${Fmt.time(it.windowStart)} to ${Fmt.time(it.windowEnd)}", fontSize = 13.sp, color = Dim)
                    }
                }
            }
            val evs = Scheduler.events(this@MainActivity, p).take(8)
            if (evs.isNotEmpty()) Section("Scheduled on this phone") {
                evs.forEach { Text("${Fmt.dayTime(it.at)}  ${if (it.wake) "ALARM " else ""}${it.title}", fontSize = 13.sp) }
            }
        }
    }

    @Composable
    private fun Status(p: Plan?, err: String?) {
        val lines = mutableListOf<Pair<String, Boolean>>()
        val last = Prefs(this).lastFetchMs
        if (last > 0) lines += "Updated ${ago(Instant.ofEpochMilli(last))}" to false
        p?.garminSync?.let { lines += "Garmin synced ${Fmt.dayTime(it)}" to p.garminStale }
        if (p?.garminStale == true) lines += "Garmin data is over 4h old; bedtimes use the schedule only" to true
        err?.let { lines += "Last refresh: $it" to true }
        p?.errors?.forEach { lines += it to true }
        lines.forEach { (t, w) -> Text(t, fontSize = 12.sp, color = if (w) Warn else Dim) }
    }

    @Composable
    private fun NextSleep(s: Sleep) {
        Section(if (s.kind == "post_night") "Next sleep (after night shift)" else "Next sleep") {
            if (s.bedtime == null) {
                Text(s.error ?: "Bedtime unavailable", color = Warn); return@Section
            }
            Text("In bed by ${Fmt.time(s.bedtime)}", fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Text(Fmt.day(s.bedtime), color = Dim)
            Spacer(Modifier.height(8.dp))
            s.latest?.let { Text("Latest ${Fmt.time(it)} for 6h sleep") }
            if (s.under6) Text("Less than 6h possible", color = Warn)
            if (s.noSleepPossible) Text("No sleep possible before wake; plan a nap", color = Warn)
            Text((if (s.wakeKind == "fixed") "Wake " else "Wake ~") + Fmt.dayTime(s.wake) +
                if (s.wakeReason.isNotBlank()) "  (${s.wakeReason})" else "")
            Text("Caffeine cutoff ${Fmt.dayTime(s.caffeineCutoff)}")
            if (s.expectedH != null && s.needH != null)
                Text("~${Fmt.dur(s.expectedH)} sleep vs ${Fmt.dur(s.needH)} need", color = Dim)
            s.changes.forEach { Text(it, fontSize = 12.sp, color = Dim) }
        }
    }

    @Composable
    private fun Section(title: String, body: @Composable () -> Unit) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2230), contentColor = Color(0xFFE6EAF0))) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                body()
            }
        }
    }

    @Composable
    private fun SettingsScreen(done: () -> Unit) {
        val pr = remember { Prefs(this) }
        var url by remember { mutableStateOf(pr.serverUrl) }
        var token by remember { mutableStateOf(pr.token) }
        var lead by remember { mutableStateOf(pr.bedLeadMin.toString()) }
        var tick by remember { mutableStateOf(0) }
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(url, { url = it }, label = { Text("Plan server") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(token, { token = it }, label = { Text("Token (from Hermes host)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(lead, { lead = it.filter(Char::isDigit) }, label = { Text("Bedtime notice, minutes before") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth())
            key(tick) {
                Toggle("Wake alarm", pr.alarmOn) { pr.alarmOn = it; tick++ }
                Toggle("Alarm on days with no fixed wake time", pr.alarmFlexible) { pr.alarmFlexible = it; tick++ }
                Toggle("Caffeine cutoff", pr.notifyCaffeine) { pr.notifyCaffeine = it; tick++ }
                Toggle("Bedtime notice", pr.notifyBedtime) { pr.notifyBedtime = it; tick++ }
                Toggle("Lights off at bedtime", pr.notifyLights) { pr.notifyLights = it; tick++ }
                Toggle("Nap before first night shift", pr.notifyNap) { pr.notifyNap = it; tick++ }
                Toggle("Pre-shift summary", pr.notifyPreshift) { pr.notifyPreshift = it; tick++ }
            }
            Permissions()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pr.token.isNotBlank()) TextButton(onClick = done) { Text("Cancel") }
                OutlinedButton(onClick = {
                    val e = Event("snooze-test", Instant.now().plusSeconds(10), true, "Wake up", "Test alarm", App.CH_ALARM)
                    Scheduler.schedule(this@MainActivity, getSystemService(android.app.AlarmManager::class.java), e)
                }) { Text("Test alarm in 10 s") }
                Button(onClick = {
                    pr.serverUrl = url; pr.token = token; pr.bedLeadMin = lead.toIntOrNull() ?: 90
                    PlanRepo.cached(this@MainActivity)?.let { Scheduler.reschedule(this@MainActivity, it) }
                    done()
                }) { Text("Save") }
            }
        }
    }

    @Composable
    private fun key(k: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

    @Composable
    private fun Toggle(label: String, value: Boolean, set: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Switch(checked = value, onCheckedChange = set)
        }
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
        if (notif && fsi) Text("Permissions OK. The alarm uses the alarm stream, so it rings through Do Not Disturb.",
            fontSize = 12.sp, color = Dim)
    }

    @Composable
    private fun PermRow(text: String, fix: () -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Warn, modifier = Modifier.weight(1f))
            TextButton(onClick = fix) { Text("Fix") }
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
