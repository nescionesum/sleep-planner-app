package io.github.nescionesum.sleepplanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object Palette {
    const val BG = 0xFF0E1116.toInt()
    const val CARD = 0xFF171C24.toInt()
    const val CARD2 = 0xFF1F2632.toInt()
    const val TRACK = 0xFF262E3B.toInt()
    const val TEXT = 0xFFE8ECF2.toInt()
    const val DIM = 0xFF8D98A8.toInt()
    const val SLEEP = 0xFF8FA8FF.toInt()
    const val SHIFT = 0xFFF2B35B.toInt()
    const val NIGHT = 0xFFB792FF.toInt()
    const val NAP = 0xFF5FD3B6.toInt()
    const val CAFFEINE = 0xFFE07A50.toInt()
    const val WARN = 0xFFF0B44C.toInt()
    const val GOOD = 0xFF6FD39A.toInt()
}

/** Next 24 h as a bar: sleep, shifts, nap window, caffeine cutoff, clock ticks. */
object Timeline {
    private const val HOURS = 24L

    data class Seg(val a: Float, val b: Float, val color: Int)

    fun segments(plan: Plan, start: Instant): Pair<List<Seg>, Float?> {
        val end = start.plus(HOURS, ChronoUnit.HOURS)
        val span = (end.toEpochMilli() - start.toEpochMilli()).toFloat()
        fun f(i: Instant) = ((i.toEpochMilli() - start.toEpochMilli()) / span).coerceIn(0f, 1f)
        fun add(out: MutableList<Seg>, a: Instant, b: Instant, c: Int) {
            if (b.isAfter(start) && a.isBefore(end)) out += Seg(f(a), f(b), c)
        }
        val out = mutableListOf<Seg>()
        for (s in plan.sleeps) {
            val bed = s.bedtime ?: continue
            val wake = s.sleepEnd ?: s.wake ?: s.needH?.let { bed.plusSeconds((it * 3600).toLong()) } ?: continue
            add(out, bed, wake, Palette.SLEEP)
        }
        for (n in plan.naps) add(out, n.windowStart, n.windowEnd, Palette.NAP)
        for (sh in plan.shifts) add(out, sh.start, sh.end, if (sh.night) Palette.NIGHT else Palette.SHIFT)
        val caf = plan.sleeps.mapNotNull { it.caffeineCutoff }
            .firstOrNull { it.isAfter(start) && it.isBefore(end) }?.let { f(it) }
        return out to caf
    }

    fun render(plan: Plan, widthPx: Int, density: Float, now: Instant = Instant.now(),
               showLabels: Boolean = true): Bitmap {
        val w = widthPx.coerceAtLeast(100)
        val barH = 12f * density
        val h = ((if (showLabels) 34f else 16f) * density).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = 2f * density
        val r = barH / 2
        p.color = Palette.TRACK
        c.drawRoundRect(RectF(0f, top, w.toFloat(), top + barH), r, r, p)

        val (segs, caf) = segments(plan, now)
        for (s in segs) {
            p.color = s.color
            val x0 = s.a * w; val x1 = maxOf(s.b * w, x0 + 2 * density)
            c.drawRoundRect(RectF(x0, top, x1, top + barH), r, r, p)
        }
        caf?.let {
            p.color = Palette.CAFFEINE
            val x = it * w
            c.drawRoundRect(RectF(x - 1.5f * density, top - 2 * density, x + 1.5f * density, top + barH + 2 * density),
                density, density, p)
        }
        // "now" dot at the left edge
        p.color = Palette.TEXT
        c.drawCircle(r, top + r, 3f * density, p)

        if (showLabels) {
            val zone = ZoneId.systemDefault()
            p.textSize = 10f * density
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            val y = top + barH + 14f * density
            p.color = Palette.DIM
            p.textAlign = Paint.Align.LEFT
            c.drawText("now", 0f, y, p)
            val nowRight = p.measureText("now") + 6f * density
            var t = now.atZone(zone).truncatedTo(ChronoUnit.HOURS)
            while (t.hour % 6 != 0 || !t.toInstant().isAfter(now.plusSeconds(1800))) t = t.plusHours(1)
            val endI = now.plus(HOURS, ChronoUnit.HOURS)
            while (t.toInstant().isBefore(endI.minusSeconds(1800))) {
                val x = (t.toInstant().toEpochMilli() - now.toEpochMilli()).toFloat() /
                    (endI.toEpochMilli() - now.toEpochMilli()) * w
                val label = when (t.hour) { 0 -> "12a"; 6 -> "6a"; 12 -> "12p"; else -> "6p" }
                val half = p.measureText(label) / 2
                if (x - half < nowRight || x + half > w) { t = t.plusHours(6); continue }
                p.color = 0x55FFFFFF
                c.drawRect(x - 0.5f * density, top + barH + 1 * density, x + 0.5f * density, top + barH + 4 * density, p)
                p.color = Palette.DIM
                p.textAlign = Paint.Align.CENTER
                c.drawText(label, x, y, p)
                t = t.plusHours(6)
            }
        }
        return bmp
    }
}
