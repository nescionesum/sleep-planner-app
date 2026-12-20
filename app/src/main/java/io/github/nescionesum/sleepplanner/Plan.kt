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
)

data class Shift(
    val label: String, val start: Instant, val end: Instant, val night: Boolean,
)

data class Nap(
    val label: String, val shiftStart: Instant, val notifyAt: Instant,
    val windowStart: Instant, val windowEnd: Instant,
)

data class Preshift(
    val label: String, val shiftStart: Instant, val notifyAt: Instant,
    val lines: List<String>, val syncStale: Boolean, val syncNudgeAt: Instant?,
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
                    )
                },
                shifts = o.objects("shifts").mapNotNull {
                    val s = it.time("start"); val e = it.time("end")
                    if (s == null || e == null) null
                    else Shift(it.str("label") ?: "", s, e, it.optBoolean("night"))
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
    fun dur(h: Double?): String {
        if (h == null) return "?"
        val m = Math.round(Math.abs(h) * 60).toInt()
        return (if (h < 0) "-" else "") + "${m / 60}h ${"%02d".format(m % 60)}m"
    }
}
