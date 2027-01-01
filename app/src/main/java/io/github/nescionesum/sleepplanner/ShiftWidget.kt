package io.github.nescionesum.sleepplanner

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.time.Instant

/** Home-screen widget: next shift countdown, bed / wake / caffeine, 24 h timeline.
 *  Display only; it reads the cached plan and never touches alarm scheduling. */
class ShiftWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) runCatching { mgr.updateAppWidget(id, build(ctx, mgr.getAppWidgetOptions(id))) }
        scheduleNextTick(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) {
        runCatching { mgr.updateAppWidget(id, build(ctx, options)) }
    }

    companion object {
        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, ShiftWidget::class.java))
            if (ids.isEmpty()) return
            for (id in ids) runCatching { mgr.updateAppWidget(id, build(ctx, mgr.getAppWidgetOptions(id))) }
            scheduleNextTick(ctx)
        }

        private fun tickIntent(ctx: Context): PendingIntent {
            val i = Intent(ctx, ShiftWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            val ids = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, ShiftWidget::class.java))
            i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            return PendingIntent.getBroadcast(ctx, 77, i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** Redraw when the countdown target passes, so the widget moves to the next shift. */
        private fun scheduleNextTick(ctx: Context) {
            val plan = PlanRepo.cached(ctx) ?: return
            val now = Instant.now()
            val next = plan.shifts.flatMap { listOf(it.start, it.end) }.filter { it.isAfter(now) }.minOrNull() ?: return
            val am = ctx.getSystemService(AlarmManager::class.java)
            am.setAndAllowWhileIdle(AlarmManager.RTC, next.toEpochMilli() + 60_000, tickIntent(ctx))
        }

        fun build(ctx: Context, options: Bundle?): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_shift)
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.w_root, open)

            val plan = PlanRepo.cached(ctx)
            if (plan == null) {
                v.setTextViewText(R.id.w_kicker, "SLEEP PLANNER")
                v.setTextViewText(R.id.w_shift, "Open the app to connect")
                v.setViewVisibility(R.id.w_count, View.GONE)
                for (id in listOf(R.id.w_bed, R.id.w_wake, R.id.w_caf)) v.setTextViewText(id, "–")
                v.setTextViewText(R.id.w_footer, "")
                return v
            }
            val now = Instant.now()
            val prefs = Prefs(ctx)

            val active = plan.shifts.firstOrNull { !it.start.isAfter(now) && it.end.isAfter(now) }
            val next = plan.shifts.firstOrNull { it.start.isAfter(now) }
            val target: Instant?
            when {
                active != null -> {
                    v.setTextViewText(R.id.w_kicker, "ON SHIFT · ENDS ${Fmt.time(active.end).uppercase()}")
                    v.setTextViewText(R.id.w_shift, active.label)
                    target = active.end
                }
                next != null -> {
                    v.setTextViewText(R.id.w_kicker, "NEXT SHIFT · ${Fmt.dayTime(next.start).uppercase()}")
                    v.setTextViewText(R.id.w_shift, next.label)
                    target = next.start
                }
                else -> {
                    v.setTextViewText(R.id.w_kicker, "NO SHIFTS IN THE PLAN")
                    v.setTextViewText(R.id.w_shift, "Off")
                    target = null
                }
            }
            if (target != null) {
                val color = if ((active ?: next)?.night == true) Palette.NIGHT else Palette.SHIFT
                v.setTextColor(R.id.w_count, color)
                v.setViewVisibility(R.id.w_count, View.VISIBLE)
                v.setChronometer(R.id.w_count,
                    SystemClock.elapsedRealtime() + (target.toEpochMilli() - System.currentTimeMillis()),
                    if (active != null) "%s left" else "in %s", true)
                v.setChronometerCountDown(R.id.w_count, true)
            } else {
                v.setViewVisibility(R.id.w_count, View.GONE)
            }

            val s = plan.sleeps.firstOrNull { (it.sleepEnd ?: it.wake ?: it.bedtime ?: now).isAfter(now) }
            v.setTextViewText(R.id.w_bed, Fmt.time(s?.bedtime))
            val alarm = s != null && Scheduler.alarmFor(prefs, s)
            if (s?.sleepEnd != null && !alarm) v.setTextViewText(R.id.w_wake, "~" + Fmt.time(s.sleepEnd))
            else v.setTextViewText(R.id.w_wake, (if (s?.wakeKind == "fixed") "" else "~") + Fmt.time(s?.wake))
            v.setTextViewText(R.id.w_wake_label,
                if (!alarm) "WAKE" else if (s?.sleepEnd != null) "ALARM" else "WAKE · ALARM")
            val caf = s?.caffeineCutoff
            v.setTextViewText(R.id.w_caf, if (caf != null && caf.isBefore(now)) "now off" else Fmt.time(caf))

            val dm = ctx.resources.displayMetrics
            val wDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)?.takeIf { it > 0 } ?: 300
            val px = ((wDp - 32) * dm.density).toInt()
            v.setImageViewBitmap(R.id.w_timeline, Timeline.render(plan, px, dm.density, now))

            val nap = plan.naps.firstOrNull { it.windowEnd.isAfter(now) }
            val footer = buildList {
                if (nap != null && nap.windowStart.isBefore(now.plusSeconds(18 * 3600)))
                    add("Nap ${Fmt.time(nap.windowStart)}–${Fmt.time(nap.windowEnd)}")
                if (s?.under6 == true) add("under 6h possible")
                if (plan.garminStale) add("Garmin stale")
                add("updated " + Fmt.time(Instant.ofEpochMilli(prefs.lastFetchMs.takeIf { it > 0 } ?: now.toEpochMilli())))
            }
            v.setTextViewText(R.id.w_footer, footer.joinToString("  ·  "))
            return v
        }
    }
}
