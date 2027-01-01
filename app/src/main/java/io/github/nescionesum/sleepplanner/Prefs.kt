package io.github.nescionesum.sleepplanner

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class BoolPref(private val p: SharedPreferences, private val key: String, private val def: Boolean) :
    ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = p.getBoolean(key, def)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) =
        p.edit().putBoolean(key, value).apply()
}

class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = p.getString("server_url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) = p.edit().putString("server_url", v.trim().trimEnd('/')).apply()
    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v.trim()).apply()

    var alarmOn by flag("alarm_on", true)
    var alarmFlexible by flag("alarm_flexible", false)
    var notifyCaffeine by flag("n_caffeine", true)
    var notifyBedtime by flag("n_bedtime", true)
    var notifyLights by flag("n_lights", true)
    var notifyNap by flag("n_nap", true)
    var notifyPreshift by flag("n_preshift", true)

    var bedLeadMin: Int
        get() = p.getInt("bed_lead", 90)
        set(v) = p.edit().putInt("bed_lead", v.coerceIn(0, 240)).apply()
    var wakeLeadMin: Int
        get() = p.getInt("wake_lead2", 75)
        set(v) = p.edit().putInt("wake_lead2", v.coerceIn(15, 240)).apply()

    /** Per wake date: minutes before the shift, overriding the default. */
    var leadOverrides: Map<String, Int>
        get() = (p.getString("lead_over", "") ?: "").split(",").mapNotNull {
            val kv = it.split(":"); if (kv.size == 2) kv[1].toIntOrNull()?.let { m -> kv[0] to m } else null
        }.toMap()
        set(v) = p.edit().putString("lead_over", v.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()

    fun setLeadOverride(date: String, minutes: Int?) {
        val m = leadOverrides.toMutableMap()
        if (minutes == null || minutes == wakeLeadMin) m.remove(date) else m[date] = minutes.coerceIn(15, 240)
        leadOverrides = m
    }

    /** Per wake date: alarm time set by hand, as minute of the day. */
    var dayAlarms: Map<String, Int>
        get() = (p.getString("day_alarms", "") ?: "").split(",").mapNotNull {
            val kv = it.split(":"); if (kv.size == 2) kv[1].toIntOrNull()?.let { m -> kv[0] to m } else null
        }.toMap()
        set(v) = p.edit().putString("day_alarms", v.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()

    fun setDayAlarm(date: String, minuteOfDay: Int?) {
        dayAlarms = if (minuteOfDay == null) dayAlarms - date
            else dayAlarms + (date to minuteOfDay.coerceIn(0, 1439))
    }

    /** Wake dates with the alarm turned off, or forced on, by hand. */
    var noAlarmDates: Set<String>
        get() = p.getStringSet("no_alarm", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("no_alarm", v).apply()
    var forceAlarmDates: Set<String>
        get() = p.getStringSet("force_alarm", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("force_alarm", v).apply()

    var weekendShiftOnly by flag("weekend_shift_only", true)

    /** Drop per-day settings for dates already past. */
    fun pruneDays(today: String) {
        leadOverrides = leadOverrides.filterKeys { it >= today }
        dayAlarms = dayAlarms.filterKeys { it >= today }
        noAlarmDates = noAlarmDates.filter { it >= today }.toSet()
        forceAlarmDates = forceAlarmDates.filter { it >= today }.toSet()
    }
    var snoozeMin: Int
        get() = p.getInt("snooze", 9)
        set(v) = p.edit().putInt("snooze", v.coerceIn(1, 30)).apply()

    var lastFetchMs: Long
        get() = p.getLong("last_fetch", 0)
        set(v) = p.edit().putLong("last_fetch", v).apply()
    var lastError: String?
        get() = p.getString("last_error", null)
        set(v) = p.edit().putString("last_error", v).apply()

    var scheduledIds: Set<String>
        get() = p.getStringSet("scheduled", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("scheduled", v).apply()

    /** Bedtime notices already shown: wake date -> bedtime epoch ms. */
    fun firedBedtime(wakeDate: String): Long = p.getLong("fired_bed_$wakeDate", 0)
    fun setFiredBedtime(wakeDate: String, ms: Long) = p.edit().putLong("fired_bed_$wakeDate", ms).apply()
    fun wasFired(id: String): Boolean = p.getBoolean("fired_$id", false)
    fun setFired(id: String) = p.edit().putBoolean("fired_$id", true).apply()

    private fun flag(key: String, def: Boolean) = BoolPref(p, key, def)

    companion object {
        fun at(date: String, minuteOfDay: Int): java.time.Instant? = runCatching {
            java.time.LocalDate.parse(date).atTime(minuteOfDay / 60, minuteOfDay % 60)
                .atZone(java.time.ZoneId.systemDefault()).toInstant()
        }.getOrNull()
        const val DEFAULT_URL = "http://192.168.211.79:8010"
    }
}
