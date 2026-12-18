package com.cryptoscr.pro

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Ищет свечи без привязки к цвету: любые цвета, белые/чёрные, пустые и закрашенные.
 * Идея: свеча = отдельный вертикальный объект, а свечи на графике идут с ровным шагом
 * и плавно переходят по высоте. Находим самую длинную такую цепочку и считаем тренд.
 * Логику сигнала можно заменить своей: интерфейс (Result) останется тем же.
 */
object Analyzer {
    class Result(val chart: Boolean, val signal: String, val conf: Int, val n: Int)

    private class Comp(val cx: Double, val y0: Int, val y1: Int) {
        val h: Int get() = y1 - y0 + 1
        val mid: Double get() = (y0 + y1) / 2.0
    }

    private fun link(a: Comp, b: Comp, s: Double): Boolean =
        abs(b.mid - a.mid) <= 1.2 * max(a.h, b.h) + 4 * s

    fun analyze(buf: ByteBuffer, w: Int, h: Int, stride: Int): Result {
        // 0) кадр уменьшаем (блок k×k = 1 клетка, тонкие линии сохраняются)
        val k = max(1, w / 540)
        val wp = w / k
        val hp = h / k
        val s = wp / 720.0

        // 1) фон = самый частый цвет
        val hist = IntArray(4096)
        var yy = 0
        while (yy < h) {
            var xx = 0
            while (xx < w) {
                val i = yy * stride + xx * 4
                val r = buf.get(i).toInt() and 255
                val g = buf.get(i + 1).toInt() and 255
                val b = buf.get(i + 2).toInt() and 255
                hist[((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)]++
                xx += 8
            }
            yy += 8
        }
        var peak = 0
        for (i in 1 until 4096) if (hist[i] > hist[peak]) peak = i
        val br = ((peak shr 8) and 15) * 16 + 8
        val bgc = ((peak shr 4) and 15) * 16 + 8
        val bb = (peak and 15) * 16 + 8

        // 2) «чернила» = пиксели, заметно отличающиеся от фона
        val ink = BooleanArray(wp * hp)
        for (py in 0 until hp) {
            for (px in 0 until wp) {
                var on = false
                loop@ for (dy in 0 until k) {
                    for (dx in 0 until k) {
                        val i = (py * k + dy) * stride + (px * k + dx) * 4
                        val r = buf.get(i).toInt() and 255
                        val g = buf.get(i + 1).toInt() and 255
                        val b = buf.get(i + 2).toInt() and 255
                        if (max(abs(r - br), max(abs(g - bgc), abs(b - bb))) >= 90) {
                            on = true
                            break@loop
                        }
                    }
                }
                ink[py * wp + px] = on
            }
        }

        // 3) длинные горизонтальные линии (уровни, ценовая линия) склеивают свечи: убираем
        val minRun = (45 * s).toInt()
        for (py in 0 until hp) {
            val row = py * wp
            var x = 0
            while (x < wp) {
                if (!ink[row + x]) { x++; continue }
                var e = x
                while (e < wp && ink[row + e]) e++
                if (e - x >= minRun) for (t in x until e) ink[row + t] = false
                x = e
            }
        }

        // 4) сшиваем куски свечей, разрезанные линией (растяжка по вертикали)
        val kd = max(2, (2 * s).roundToInt())
        val dil = BooleanArray(wp * hp)
        for (px in 0 until wp) {
            var last = -1000000
            for (py in 0 until hp) {
                if (ink[py * wp + px]) last = py
                if (py - last <= kd) dil[py * wp + px] = true
            }
            var next = 1000000
            for (py in hp - 1 downTo 0) {
                if (ink[py * wp + px]) next = py
                if (next - py <= kd) dil[py * wp + px] = true
            }
        }

        // 5) связные объекты; подходят по размеру только «свечеподобные»
        val seen = BooleanArray(wp * hp)
        val stack = IntArray(wp * hp)
        val comps = ArrayList<Comp>()
        for (start in dil.indices) {
            if (!dil[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var x0 = wp; var x1 = 0; var y0 = hp; var y1 = 0
            while (sp > 0) {
                val p = stack[--sp]
                val px = p % wp
                val py = p / wp
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = px + dx
                        val ny = py + dy
                        if (nx < 0 || ny < 0 || nx >= wp || ny >= hp) continue
                        val q = ny * wp + nx
                        if (dil[q] && !seen[q]) { seen[q] = true; stack[sp++] = q }
                    }
                }
            }
            val ch = y1 - y0 + 1
            val cw = x1 - x0 + 1
            if (ch >= 6 * s + 2 * kd && ch <= hp * 0.5 && cw <= 40 * s) {
                comps.add(Comp((x0 + x1) / 2.0, y0, y1))
            }
        }
        comps.sortBy { it.cx }
        val m = comps.size
        if (m < 10) return Result(false, "WAIT", 0, m)
        val cx = DoubleArray(m) { comps[it].cx }

        // 6) шаг между свечами: самое частое расстояние между «соседями»
        val hist2 = HashMap<Int, Int>()
        for (i in 0 until m) {
            for (j in i + 1 until min(m, i + 6)) {
                val dx = cx[j] - cx[i]
                if (dx > 60 * s) break
                if (dx >= 4 * s && link(comps[i], comps[j], s)) {
                    val key = (dx * 2).roundToInt()
                    hist2[key] = (hist2[key] ?: 0) + 1
                }
            }
        }
        if (hist2.isEmpty()) return Result(false, "WAIT", 0, 0)
        val ranked = hist2.keys.sortedByDescending { kq ->
            val p = kq / 2.0
            hist2.entries.filter { abs(it.key / 2.0 - p) <= max(1.0, 0.15 * p) }.sumOf { it.value }
        }
        val cands = ArrayList<Double>()
        for (kq in ranked) {
            val p = kq / 2.0
            if (cands.all { abs(p - it) > max(1.5, 0.2 * it) }) cands.add(p)
            if (cands.size >= 4) break
        }

        // 7) самая длинная цепочка с ровным шагом (допускается один пропуск)
        var best: List<Int> = emptyList()
        for (pitch in cands) {
            val tol = max(1.5, 0.18 * pitch)
            val len = IntArray(m) { 1 }
            val prev = IntArray(m) { -1 }
            for (j in 0 until m) {
                var i = j - 1
                while (i >= 0) {
                    val dx = cx[j] - cx[i]
                    if (dx > 2 * pitch + 2 * tol) break
                    for (kk in 1..2) {
                        if (abs(dx - kk * pitch) <= tol * kk && len[i] + 1 > len[j] && link(comps[i], comps[j], s)) {
                            len[j] = len[i] + 1
                            prev[j] = i
                        }
                    }
                    i--
                }
            }
            var j = 0
            for (t in 1 until m) if (len[t] > len[j]) j = t
            val chain = ArrayList<Int>()
            while (j != -1) { chain.add(j); j = prev[j] }
            chain.reverse()
            if (chain.size > best.size) best = chain
        }

        val ch = best.map { comps[it] }
        val n = ch.size
        if (n < 10) return Result(false, "WAIT", 0, n)

        // 8) у текста высота и положение одинаковые, у свечей разные
        val hs = ch.map { it.h.toDouble() }
        val meanH = hs.average()
        val stdH = sqrt(hs.map { (it - meanH) * (it - meanH) }.average())
        val mids = ch.map { it.mid }
        val meanM = mids.average()
        val stdM = sqrt(mids.map { (it - meanM) * (it - meanM) }.average())
        val medH = hs.sorted()[n / 2]
        if (!(stdH / meanH >= 0.25 || stdM >= 0.5 * medH)) return Result(false, "WAIT", 0, n)

        // 9) тренд по последним 30 свечам: наклон линии через середины свечей
        val last = ch.takeLast(30)
        val nn = last.size
        val mm = DoubleArray(nn) { -last[it].mid }
        val xm = (nn - 1) / 2.0
        val ym = mm.average()
        var num = 0.0
        var den = 0.0
        for (i in 0 until nn) {
            num += (i - xm) * (mm[i] - ym)
            den += (i - xm) * (i - xm)
        }
        val range = max(1, last.maxOf { it.y1 } - last.minOf { it.y0 })
        val frac = num / den * (nn - 1) / range
        val signal = when {
            frac > 0.15 -> "BUY"
            frac < -0.15 -> "SELL"
            else -> "WAIT"
        }
        return Result(true, signal, min(99, (abs(frac) * 100).toInt()), n)
    }
}
