package io.github.nescionesum.sleepplanner

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val alarm = NotificationChannel(CH_ALARM, "Wake alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Wake-up alarm. Uses the alarm stream, so it rings in Do Not Disturb."
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800)
            setBypassDnd(true)
        }
        val plan = NotificationChannel(CH_PLAN, "Sleep plan", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Caffeine cutoff, bedtime, lights off, nap and pre-shift notices."
        }
        nm.createNotificationChannels(listOf(alarm, plan))
        enqueueRefresh(this)
    }

    companion object {
        const val CH_ALARM = "wake_alarm_v1"
        const val CH_PLAN = "plan_v1"

        fun enqueueRefresh(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        PlanRepo.refresh(applicationContext)
        return Result.success() // offline is normal (VPN off); try again next period
    }
}
