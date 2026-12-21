package io.github.nescionesum.sleepplanner

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.time.Instant

const val WAKE_NOTIF_ID = 4242

/** Plan notifications: caffeine, bedtime, lights off, nap, pre-shift, sync. */
class NotifyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val title = intent.getStringExtra("title") ?: "Sleep Planner"
        val text = intent.getStringExtra("text") ?: ""
        val p = Prefs(ctx)
        p.setFired(id)
        intent.getStringExtra("bedWakeDate")?.let { p.setFiredBedtime(it, intent.getLongExtra("bedMs", 0)) }
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, App.CH_PLAN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id.hashCode(), n)
    }
}

/** Wake alarm: insistent alarm-category notification with a full-screen activity. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: "wake"
        Prefs(ctx).setFired(id)
        ring(ctx, intent.getStringExtra("text") ?: "Planned wake")
    }

    companion object {
        fun ring(ctx: Context, reason: String) {
            val full = PendingIntent.getActivity(ctx, 1,
                Intent(ctx, AlarmActivity::class.java).putExtra("reason", reason)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, App.CH_ALARM)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Wake up")
                .setContentText(reason)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setFullScreenIntent(full, true)
                .setContentIntent(full)
                .setOngoing(true)
                .setTimeoutAfter(15 * 60_000L)
                .addAction(0, "Snooze", action(ctx, AlarmActionReceiver.SNOOZE))
                .addAction(0, "Dismiss", action(ctx, AlarmActionReceiver.DISMISS))
                .setDeleteIntent(action(ctx, AlarmActionReceiver.DISMISS))
                .build()
            n.flags = n.flags or Notification.FLAG_INSISTENT
            ctx.getSystemService(NotificationManager::class.java).notify(WAKE_NOTIF_ID, n)
        }

        private fun action(ctx: Context, a: String) = PendingIntent.getBroadcast(ctx, a.hashCode(),
            Intent(ctx, AlarmActionReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

        fun snooze(ctx: Context) {
            stop(ctx)
            val mins = Prefs(ctx).snoozeMin
            val e = Event("snooze", Instant.now().plusSeconds(mins * 60L), true, "Wake up",
                "Snoozed $mins min", App.CH_ALARM)
            Scheduler.schedule(ctx, ctx.getSystemService(AlarmManager::class.java), e)
        }

        fun stop(ctx: Context) {
            ctx.getSystemService(NotificationManager::class.java).cancel(WAKE_NOTIF_ID)
        }
    }
}

class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            SNOOZE -> WakeReceiver.snooze(ctx)
            DISMISS -> WakeReceiver.stop(ctx)
        }
        ctx.sendBroadcast(Intent(AlarmActivity.CLOSE).setPackage(ctx.packageName))
    }

    companion object {
        const val SNOOZE = "io.github.nescionesum.sleepplanner.SNOOZE"
        const val DISMISS = "io.github.nescionesum.sleepplanner.DISMISS"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        PlanRepo.cached(ctx)?.let { Scheduler.reschedule(ctx, it) }
        runCatching { ShiftWidget.updateAll(ctx) }
        App.enqueueRefresh(ctx)
    }
}
