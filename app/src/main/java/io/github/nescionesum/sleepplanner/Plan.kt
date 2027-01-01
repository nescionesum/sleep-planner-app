package io.github.nescionesum.sleepplanner

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class Sleep(
    val wakeDate: String,
    val kind: String,
    val bedtime: Instant?,
    val latest: Instant?,
    val under6: Boolean,
    val wake: Instant?,
    val wakeKind: String,
    val wakeReason: String,
    val needH: Double?,
    val expectedH: Double?,
    val caffeineCutoff: Instant?,
    val changes: List<String>,
    val provisional: Boolean,
    val noSleepPossible: Boolean,
    val error: String?,
    /** Evening and night shifts: when sleep should end by itself. [wake] is then the later alarm. */
    val sleepEnd: Instant? = null,
    /** Shift start minus [leadMin], whatever [wake] is. Null on days off. */
    val shiftAlarm: Instant? = null,
    val shiftReason: String = "",
    val leadMin: Int? = null,
    val schoolDay: Boolean = false,
    /** The alarm was changed on the phone and the bedtime does not reflect it yet. */
    val bedtimePending: Boolean = false,
) {
    /** Apply this phone's alarm choices, so they work even when the server can't be reached. */
    fun withChoices(p: Prefs): Sleep {
        val own = p.dayAlarms[wakeDate]
        val lead = p.leadOverrides[wakeDate] ?: p.wakeLeadMin
        val shift = shiftAlarm?.plusSeconds(((leadMin ?: lead) - lead) * 60L)
        val target = if (own != null) Prefs.at(wakeDate, own) else shift
        if (target == null) return if (wakeReason != OWN) this
            else copy(wakeKind = "estimated", wakeReason = "flexible", shiftAlarm = shift, bedtimePending = true)
        val reason = if (own != null) OWN else shiftReason
        if (target == wake) return copy(wakeKind = "fixed", wakeReason = reason, shiftAlarm = shift, leadMin = lead)
        val end = (sleepEnd ?: wake)?.takeIf { it.isBefore(target) }
        return copy(wake = target, wakeKind = "fixed", wakeReason = reason, sleepEnd = end,
            shiftAlarm = shift, leadMin = lead, bedtimePending = true)
    }

    companion object { const val OWN = "your alarm" }
}

data class Coworker(val name: String, val label: String, val site: String,
                    val start: Instant, val end: Instant, val overlapMin: Int, val self: Boolean = false)

data class Shift(
    val label: String, val start: Instant, val end: Instant, val night: Boolean,
    val site: String = "", val coworkers: List<Coworker> = emptyList(),
)

data class Nap(
    val label: String, val shiftStart: Instant, val notifyAt: Instant,
    val windowStart: Instant, val windowEnd: Instant,
)

data class Preshift(
    val label: String, val shiftStart: Instant, val notifyAt: Instant,
    val lines: List<String>, val syncStale: Boolean, val syncNudgeAt: Instant?,
)

data class DayPoint(val date: String, val sleepH: Double?, val hrv: Double?, val score: Double?)

data class Recovery(
    val debtH: Double?, val needH: Double?,
    val lastSleepH: Double?, val lastScore: Int?, val lastScoreClass: String?,
    val hrv: Double?, val hrvStatus: String?, val hrvBaseLo: Double?, val hrvBaseHi: Double?,
    val rhr: Double?, val series: List<DayPoint>,
)

data class Plan(
    val generated: Instant?,
    val garminSync: Instant?,
    val garminStale: Boolean,
    val errors: List<String>,
    val sleeps: List<Sleep>,
    val shifts: List<Shift>,
    val naps: List<Nap>,
    val preshift: List<Preshift>,
    val coverageEnd: String?,
    val recovery: Recovery?,
) {
    companion object {
        fun parse(text: String): Plan {
            val o = JSONObject(text)
            return Plan(
                generated = o.time("generated"),
                garminSync = o.time("garmin_sync"),
                garminStale = o.optBoolean("garmin_stale", true),
                errors = o.strings("errors"),
                sleeps = o.objects("sleeps").map {
                    Sleep(
                        wakeDate = it.str("wake_date") ?: "",
                        kind = it.str("kind") ?: "normal",
                        bedtime = it.time("bedtime"),
                        latest = it.time("latest"),
                        under6 = it.optBoolean("under6"),
                        wake = it.time("wake"),
                        wakeKind = it.str("wake_kind") ?: "estimated",
                        wakeReason = it.str("wake_reason") ?: "",
                        needH = it.dbl("need_h"),
                        expectedH = it.dbl("expected_h"),
                        caffeineCutoff = it.time("caffeine_cutoff"),
                        changes = it.strings("changes"),
                        provisional = it.optBoolean("provisional"),
                        noSleepPossible = it.optBoolean("no_sleep_possible"),
                        error = it.str("error"),
                        sleepEnd = it.time("sleep_end"),
                        shiftAlarm = it.time("shift_alarm"),
                        shiftReason = it.str("shift_reason") ?: "",
                        leadMin = it.dbl("lead_min")?.toInt(),
                        schoolDay = it.optBoolean("school_day"),
                    )
                },
                shifts = o.objects("shifts").mapNotNull {
                    val s = it.time("start"); val e = it.time("end")
                    if (s == null || e == null) null
                    else Shift(it.str("label") ?: "", s, e, it.optBoolean("night"), it.str("site") ?: "",
                        it.objects("coworkers").mapNotNull { c ->
                            val cs = c.time("start"); val ce = c.time("end")
                            if (cs == null || ce == null) null
                            else Coworker(c.str("name") ?: "", c.str("label") ?: "", c.str("site") ?: "",
                                cs, ce, c.optInt("overlap_min"), c.optBoolean("self"))
                        })
                },
                naps = o.objects("naps").mapNotNull {
                    val a = it.time("shift_start"); val n = it.time("notify_at")
                    val ws = it.time("window_start"); val we = it.time("window_end")
                    if (a == null || n == null || ws == null || we == null) null
                    else Nap(it.str("label") ?: "", a, n, ws, we)
                },
                preshift = o.objects("preshift").mapNotNull {
                    val a = it.time("shift_start"); val n = it.time("notify_at")
                    if (a == null || n == null) null
                    else Preshift(it.str("label") ?: "", a, n, it.strings("lines"),
                        it.optBoolean("sync_stale"), it.time("sync_nudge_at"))
                },
                coverageEnd = o.str("coverage_end"),
                recovery = o.optJSONObject("recovery")?.let { r ->
                    Recovery(
                        debtH = r.dbl("debt_h"), needH = r.dbl("need_h"),
                        lastSleepH = r.dbl("last_sleep_h"), lastScore = r.dbl("last_score")?.toInt(),
                        lastScoreClass = r.str("last_score_class"),
                        hrv = r.dbl("hrv"), hrvStatus = r.str("hrv_status"),
                        hrvBaseLo = r.dbl("hrv_base_lo"), hrvBaseHi = r.dbl("hrv_base_hi"),
                        rhr = r.dbl("rhr"),
                        series = r.objects("series").map {
                            DayPoint(it.str("date") ?: "", it.dbl("sleep_h"), it.dbl("hrv"), it.dbl("score"))
                        },
                    )
                },
            )
        }
    }
}

private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null
private fun JSONObject.dbl(k: String): Double? = if (has(k) && !isNull(k)) getDouble(k) else null
private fun JSONObject.time(k: String): Instant? = str(k)?.let {
    runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
}
private fun JSONObject.objects(k: String): List<JSONObject> {
    val a: JSONArray = optJSONArray(k) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
private fun JSONObject.strings(k: String): List<String> {
    val a: JSONArray = optJSONArray(k) ?: return emptyList()
    return (0 until a.length()).map { a.optString(it) }
}

object Fmt {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val t = DateTimeFormatter.ofPattern("h:mm a")
    private val dt = DateTimeFormatter.ofPattern("EEE h:mm a")
    private val d = DateTimeFormatter.ofPattern("EEE MMM d")
    fun time(i: Instant?): String = i?.atZone(zone)?.format(t) ?: "?"
    fun dayTime(i: Instant?): String = i?.atZone(zone)?.format(dt) ?: "?"
    fun day(i: Instant?): String = i?.atZone(zone)?.format(d) ?: "?"
    fun countdown(to: Instant, now: Instant = Instant.now()): String {
        val m = java.time.Duration.between(now, to).toMinutes()
        if (m <= 0) return "now"
        val d = m / 1440; val h = (m % 1440) / 60; val mm = m % 60
        return when {
            d > 0 -> "in ${d}d ${h}h"
            h > 0 -> "in ${h}h ${"%02d".format(mm)}m"
            else -> "in ${mm}m"
        }
    }
    fun dur(h: Double?): String {
        if (h == null) return "?"
        val m = Math.round(Math.abs(h) * 60).toInt()
        return (if (h < 0) "-" else "") + "${m / 60}h ${"%02d".format(m % 60)}m"
    }
}
