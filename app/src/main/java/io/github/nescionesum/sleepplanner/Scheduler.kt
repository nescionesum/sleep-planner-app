package io.github.nescionesum.sleepplanner

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class Event(
    val id: String,
    val at: Instant,
    val wake: Boolean,
    val title: String,
    val text: String,
    val channel: String = App.CH_PLAN,
    val bedWakeDate: String? = null,
    val bedMs: Long = 0,
)

object Scheduler {
    /** Single rule for whether a sleep gets a wake alarm; used by scheduling, UI and widget. */
    fun alarmFor(p: Prefs, s: Sleep): Boolean {
        if (!p.alarmOn || s.wake == null) return false
        if (s.wakeDate in p.noAlarmDates) return false
        if (s.wakeDate in p.dayAlarms || s.wakeDate in p.forceAlarmDates) return true
        return autoAlarm(p, s)
    }

    /** What the rules give before any per-day switch. */
    fun autoAlarm(p: Prefs, s: Sleep): Boolean {
        if (s.wake == null) return false
        if (s.shiftAlarm != null || s.wakeReason.startsWith("shift")) return true
        val weekend = runCatching {
            LocalDate.parse(s.wakeDate).dayOfWeek.value >= 6
        }.getOrDefault(false)
        return p.alarmFlexible && !(weekend && p.weekendShiftOnly)
    }

    private const val DRIFT_MS = 30 * 60_000L
    private const val HORIZON_DAYS = 7L

    fun events(ctx: Context, plan: Plan, now: Instant = Instant.now()): List<Event> {
        val p = Prefs(ctx)
        val out = mutableListOf<Event>()
        val horizon = now.plusSeconds(HORIZON_DAYS * 86400)

        for (s in plan.sleeps) {
            val wakeTxt = s.wake?.let {
                (if (s.sleepEnd != null) "Up by " else if (s.wakeKind == "fixed") "Wake " else "Wake ~") + Fmt.time(it) +
                    (if (s.wakeReason.isNotBlank()) " (${s.wakeReason})" else "")
            } ?: ""

            if (s.wake != null && alarmFor(p, s)) {
                // the time is part of a fixed alarm's id, so one moved later still rings
                val id = "wake|${s.wakeDate}" + if (s.wakeKind == "fixed") "|${s.wake.epochSecond / 60}" else ""
                out += Event(id, s.wake, true, "Wake up",
                    s.wakeReason.ifBlank { "Planned wake" }, App.CH_ALARM)
            }
            val bed = s.bedtime ?: continue
            if (p.notifyCaffeine && s.caffeineCutoff != null) {
                out += Event("caf|${s.wakeDate}", s.caffeineCutoff, false, "Caffeine cutoff",
                    "No more caffeine from now. Bedtime ${Fmt.time(bed)}.")
            }
            if (p.notifyBedtime) {
                val fired = p.firedBedtime(s.wakeDate)
                val drifted = fired != 0L && Math.abs(fired - bed.toEpochMilli()) >= DRIFT_MS
                if (fired == 0L || drifted) {
                    var at = bed.minusSeconds(p.bedLeadMin * 60L)
                    // plan arrived late or bedtime moved: tell now if bedtime is still ahead
                    if (at.isBefore(now) && bed.isAfter(now)) at = now.plusSeconds(5)
                    val lines = mutableListOf<String>()
                    var l1 = "In bed by ${Fmt.time(bed)}."
                    if (s.latest != null) l1 += " Latest ${Fmt.time(s.latest)} (6h sleep)."
                    else if (s.under6) l1 += " Under 6h possible."
                    if (plan.garminStale) l1 += " Garmin stale, schedule only."
                    lines += l1
                    if (wakeTxt.isNotBlank()) lines += "$wakeTxt."
                    if (s.expectedH != null && s.needH != null)
                        lines += "~${Fmt.dur(s.expectedH)} sleep vs ${Fmt.dur(s.needH)} need."
                    if (s.changes.isNotEmpty()) lines += "Changed: " + s.changes.joinToString("; ") + "."
                    out += Event("bed|${s.wakeDate}", at, false,
                        if (drifted) "Updated bedtime ${Fmt.time(bed)}" else "Bedtime ${Fmt.time(bed)}",
                        lines.joinToString("\n"), bedWakeDate = s.wakeDate, bedMs = bed.toEpochMilli())
                }
            }
            if (p.notifyLights) {
                out += Event("lights|${s.wakeDate}", bed, false, "Lights off",
                    "Screens down, lights off. $wakeTxt".trim())
            }
        }

        if (p.notifyNap) for (n in plan.naps) {
            out += Event("nap|${n.shiftStart.epochSecond}", n.notifyAt, false, "Nap before ${n.label}",
                "First night of a run. ~90 min nap, ${Fmt.time(n.windowStart)} to ${Fmt.time(n.windowEnd)}.")
        }

        if (p.notifyPreshift) for (x in plan.preshift) {
            out += Event("pre|${x.shiftStart.epochSecond}", x.notifyAt, false,
                x.lines.firstOrNull() ?: "Pre-shift · ${x.label}",
                x.lines.drop(1).joinToString("\n"))
            if (x.syncStale && x.syncNudgeAt != null) {
                out += Event("sync|${x.shiftStart.epochSecond}", x.syncNudgeAt, false,
                    "Garmin hasn't synced",
                    "Open Garmin Connect so the ${Fmt.time(x.shiftStart)} pre-shift summary has last night's data.")
            }
        }

        plan.coverageEnd?.let { ce ->
            runCatching {
                val at = LocalDate.parse(ce).minusDays(1).atTime(LocalTime.of(18, 0))
                    .atZone(ZoneId.systemDefault()).toInstant()
                out += Event("coverage|$ce", at, false, "Shift schedule ends $ce",
                    "Send Hermes the next schedule PDF so the plan keeps going.")
            }
        }

        // bedtime repeats are governed by the drift rule above; everything else fires once per id
        return out.filter {
            it.at.isAfter(now) && it.at.isBefore(horizon) &&
                (it.id.startsWith("bed|") || !p.wasFired(it.id))
        }.sortedBy { it.at }
    }

    fun reschedule(ctx: Context, plan: Plan) {
        val p = Prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        for (id in p.scheduledIds) am.cancel(pending(ctx, id, null))
        val evs = events(ctx, plan)
        for (e in evs) schedule(ctx, am, e)
        p.scheduledIds = evs.map { it.id }.toSet()
    }

    fun schedule(ctx: Context, am: AlarmManager, e: Event) {
        val pi = pending(ctx, e.id, e)
        if (e.wake) {
            val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(e.at.toEpochMilli(), show), pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, e.at.toEpochMilli(), pi)
        }
    }

    fun pending(ctx: Context, id: String, e: Event?): PendingIntent {
        val wake = id.startsWith("wake|") || id.startsWith("snooze")
        val i = Intent(ctx, if (wake) WakeReceiver::class.java else NotifyReceiver::class.java)
            .setData(Uri.parse("sleepplanner://event/" + Uri.encode(id)))
        if (e != null) {
            i.putExtra("id", e.id).putExtra("title", e.title).putExtra("text", e.text)
                .putExtra("bedWakeDate", e.bedWakeDate).putExtra("bedMs", e.bedMs)
        }
        return PendingIntent.getBroadcast(ctx, 0, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
