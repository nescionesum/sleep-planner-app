package io.github.nescionesum.sleepplanner

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object PlanRepo {
    private fun file(ctx: Context) = File(ctx.filesDir, "plan.json")

    fun cached(ctx: Context): Plan? = runCatching {
        val f = file(ctx)
        if (!f.exists()) return@runCatching null
        val prefs = Prefs(ctx)
        Plan.parse(f.readText()).let { p -> p.copy(sleeps = p.sleeps.map { it.withChoices(prefs) }) }
    }.getOrNull()

    /** Fetch from the Hermes host, cache, reschedule. Returns error text or null. */
    fun refresh(ctx: Context, fresh: Boolean = false): String? {
        val prefs = Prefs(ctx)
        val err = try {
            prefs.pruneDays(java.time.LocalDate.now().toString())
            val over = prefs.leadOverrides.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }
            val own = prefs.dayAlarms.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }
            val url = URL(prefs.serverUrl + "/plan.json?wake_lead=" + prefs.wakeLeadMin +
                (if (over.isNotEmpty()) "&lead_over=$over" else "") +
                (if (own.isNotEmpty()) "&day_alarms=$own" else "") + if (fresh) "&fresh=1" else "")
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 180_000
            c.setRequestProperty("Authorization", "Bearer " + prefs.token)
            try {
                val code = c.responseCode
                if (code != 200) {
                    "server returned $code" + when (code) {
                        401 -> " (check the token in Settings)"
                        else -> ""
                    }
                } else {
                    val text = c.inputStream.bufferedReader().readText()
                    val got = Plan.parse(text) // validate before replacing the cache
                    if (got.sleeps.isEmpty()) {
                        // an empty plan would cancel every alarm
                        "server sent an empty plan, kept the last one. " + got.errors.joinToString("; ")
                    } else {
                        val tmp = File(ctx.filesDir, "plan.json.tmp")
                        tmp.writeText(text)
                        tmp.renameTo(file(ctx))
                        prefs.lastFetchMs = System.currentTimeMillis()
                        null
                    }
                }
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            "can't reach server (${e.javaClass.simpleName}); VPN on?"
        }
        prefs.lastError = err
        cached(ctx)?.let { Scheduler.reschedule(ctx, it) }
        runCatching { ShiftWidget.updateAll(ctx) }
        return err
    }
}
