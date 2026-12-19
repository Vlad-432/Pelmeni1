package com.cryptoscr.pro

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Находит свечи на кадре без привязки к цвету, собирает из них ряд цен
 * и считает сигнал выбранным видом анализа (Signals).
 * Индикаторы считаются по картинке, то есть приблизительно: цена свечи берётся как середина high-low.
 */
object Analyzer {
    class Result(val chart: Boolean, val signal: String, val conf: Int, val n: Int, val exp: Int)

    private class Comp(val cx: Double, val y0: Int, val y1: Int, val cw: Int) {
        val h: Int get() = y1 - y0 + 1
        val mid: Double get() = (y0 + y1) / 2.0
    }

    private fun none(n: Int) = Result(false, "WAIT", 0, n, 0)

    fun analyze(buf: ByteBuffer, w: Int, h: Int, stride: Int, mode: String, tf: Int): Result {
        // масштаб по короткой стороне, чтобы портрет и ландшафт считались одинаково
        val sx = min(w, h) / 720.0
        // по горизонтали берём каждый пиксель (иначе плотный график слипается), по вертикали сжимаем
        val ky = max(1, min(w, h) / 540)
        val hp = h / ky
        val sy = sx / ky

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
        val ink = BooleanArray(w * hp)
        for (py in 0 until hp) {
            for (x in 0 until w) {
                var on = false
                for (dy in 0 until ky) {
                    val i = (py * ky + dy) * stride + x * 4
                    val r = buf.get(i).toInt() and 255
                    val g = buf.get(i + 1).toInt() and 255
                    val b = buf.get(i + 2).toInt() and 255
                    if (max(abs(r - br), max(abs(g - bgc), abs(b - bb))) >= 90) { on = true; break }
                }
                ink[py * w + x] = on
            }
        }

        // 3) длинные горизонтальные линии (уровни, ценовая линия) склеивают свечи: убираем
        val minRun = (45 * sx).toInt()
        for (py in 0 until hp) {
            val row = py * w
            var x = 0
            while (x < w) {
                if (!ink[row + x]) { x++; continue }
                var e = x
                while (e < w && ink[row + e]) e++
                if (e - x >= minRun) for (t in x until e) ink[row + t] = false
                x = e
            }
        }

        // 4) сшиваем куски свечей, разрезанные линией (растяжка по вертикали)
        val kd = max(2, (2 * sy).roundToInt())
        val dil = BooleanArray(w * hp)
        for (x in 0 until w) {
            var last = -1000000
            for (py in 0 until hp) {
                if (ink[py * w + x]) last = py
                if (py - last <= kd) dil[py * w + x] = true
            }
            var next = 1000000
            for (py in hp - 1 downTo 0) {
                if (ink[py * w + x]) next = py
                if (next - py <= kd) dil[py * w + x] = true
            }
        }

        // 5) связные объекты; подходят по размеру только «свечеподобные»
        val seen = BooleanArray(w * hp)
        val stack = IntArray(w * hp)
        val comps = ArrayList<Comp>()
        for (start in dil.indices) {
            if (!dil[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var x0 = w; var x1 = 0; var y0 = hp; var y1 = 0
            while (sp > 0) {
                val p = stack[--sp]
                val px = p % w
                val py = p / w
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = px + dx
                        val ny = py + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= hp) continue
                        val q = ny * w + nx
                        if (dil[q] && !seen[q]) { seen[q] = true; stack[sp++] = q }
                    }
                }
            }
            val ch = y1 - y0 + 1
            val cw = x1 - x0 + 1
            if (ch >= 6 * sy + 2 * kd && ch <= hp * 0.5 && cw <= 40 * sx) {
                comps.add(Comp((x0 + x1) / 2.0, y0, y1, cw))
            }
        }
        comps.sortBy { it.cx }
        val m = comps.size
        if (m < 10) return none(m)
        val cx = DoubleArray(m) { comps[it].cx }

        // 6) шаг между свечами: частота расстояний между «соседями»
        val hist2 = HashMap<Int, Int>()
        for (i in 0 until m) {
            for (j in i + 1 until min(m, i + 6)) {
                val dx = cx[j] - cx[i]
                if (dx > 60 * sx) break
                if (dx >= 2.5 * sx && link(comps[i], comps[j], sy)) {
                    val key = (dx * 2).roundToInt()
                    hist2[key] = (hist2[key] ?: 0) + 1
                }
            }
        }
        if (hist2.isEmpty()) return none(0)
        fun support(kq: Int): Int =
            hist2.entries.filter { abs(it.key - kq) <= max(2.0, 0.15 * kq) }.sumOf { it.value }
        val ranked = hist2.keys.sortedByDescending { support(it) }
        val cands = ArrayList<Double>()
        for (kq in ranked) {
            val p = kq / 2.0
            if (cands.all { abs(p - it) > max(1.5, 0.2 * it) }) cands.add(p)
            if (cands.size >= 4) break
        }

        // 7) самая длинная цепочка с ровным шагом (допускается один пропуск)
        var best: List<Int> = emptyList()
        var bestP = 0.0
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
                        if (abs(dx - kk * pitch) <= tol * kk && len[i] + 1 > len[j] && link(comps[i], comps[j], sy)) {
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
            if (chain.size > best.size) { best = chain; bestP = pitch }
        }
        val ch = best.map { comps[it] }
        val n = ch.size
        if (n < 10) return none(n)

        // 8) у текста высота и положение одинаковые, у свечей разные
        val hs = ch.map { it.h.toDouble() }
        val meanH = hs.average()
        val stdH = sqrt(hs.map { (it - meanH) * (it - meanH) }.average())
        val meanM = ch.map { it.mid }.average()
        val stdM = sqrt(ch.map { (it.mid - meanM) * (it.mid - meanM) }.average())
        val medH = hs.sorted()[n / 2]
        if (!(stdH / meanH >= 0.25 || stdM >= 0.5 * medH)) return none(n)

        // 9) шаг свечи: если цепочка плотная, берём её шаг, иначе основной шаг (график сильно отдалён)
        val xmin = ch.first().cx
        val xmax = ch.last().cx
        val coverage = n / ((xmax - xmin) / bestP + 1)
        var pFinal = bestP
        if (coverage < 0.75) {
            var top = 0
            for (kq in hist2.keys) top = max(top, support(kq))
            for (kq in hist2.keys.sorted()) {
                if (support(kq) >= 0.5 * top) { pFinal = max(2.5 * sx, kq / 2.0); break }
            }
        }

        // 10) ряд свечей по сетке шага: слипшиеся свечи тоже попадают в свои ячейки
        val slots = ((xmax - xmin) / pFinal).roundToInt() + 1
        val loBand = ch.minOf { it.y0 } - 2 * medH
        val hiBand = ch.maxOf { it.y1 } + 2 * medH
        val top = IntArray(slots) { Int.MAX_VALUE }
        val bot = IntArray(slots) { Int.MIN_VALUE }
        for (c in comps) {
            if (c.y1 < loBand || c.y0 > hiBand) continue
            val a = c.cx - c.cw / 2.0
            val b = c.cx + c.cw / 2.0
            val i0 = max(0, ((a - xmin) / pFinal - 0.5).toInt() - 1)
            val i1 = min(slots - 1, ((b - xmin) / pFinal + 0.5).toInt() + 1)
            for (i in i0..i1) {
                val xc = xmin + i * pFinal
                val ov = min(xc + pFinal / 2, b) - max(xc - pFinal / 2, a)
                if (ov >= 0.35 * pFinal) {
                    top[i] = min(top[i], c.y0)
                    bot[i] = max(bot[i], c.y1)
                }
            }
        }
        var lt = Int.MAX_VALUE; var lb = Int.MIN_VALUE
        for (i in 0 until slots) {
            if (top[i] == Int.MAX_VALUE) { if (lt != Int.MAX_VALUE) { top[i] = lt; bot[i] = lb } }
            else { lt = top[i]; lb = bot[i] }
        }
        lt = Int.MAX_VALUE; lb = Int.MIN_VALUE
        for (i in slots - 1 downTo 0) {
            if (top[i] == Int.MAX_VALUE) { if (lt != Int.MAX_VALUE) { top[i] = lt; bot[i] = lb } }
            else { lt = top[i]; lb = bot[i] }
        }
        if (top[0] == Int.MAX_VALUE) return none(n)

        // цена растёт вверх: меняем знак; растяжку по вертикали убираем
        val hi = DoubleArray(slots) { -(top[it] + kd).toDouble() }
        val lo = DoubleArray(slots) { -(bot[it] - kd).toDouble() }
        val c = DoubleArray(slots) { (hi[it] + lo[it]) / 2.0 }

        val v = Signals.score(mode, c, hi, lo)
        val signal = when {
            v > 0.25 -> "BUY"
            v < -0.25 -> "SELL"
            else -> "WAIT"
        }
        val conf = min(99, (abs(v) * 100).toInt())
        return Result(true, signal, conf, slots, if (signal == "WAIT") 0 else Signals.expiry(tf, conf))
    }

    private fun link(a: Comp, b: Comp, sy: Double): Boolean =
        abs(b.mid - a.mid) <= 1.2 * max(a.h, b.h) + 4 * sy
}

/** Виды анализа. Оценка от -1 (вниз) до +1 (вверх), считается по последним свечам. */
object Signals {
    private fun clamp(v: Double) = max(-1.0, min(1.0, v))

    private fun ema(x: DoubleArray, n: Int): DoubleArray {
        val a = 2.0 / (n + 1)
        val out = DoubleArray(x.size)
        var e = x[0]
        for (i in x.indices) { e = a * x[i] + (1 - a) * e; out[i] = e }
        return out
    }

    fun score(mode: String, c: DoubleArray, hi: DoubleArray, lo: DoubleArray): Double {
        val n = c.size

        fun trend(): Double {
            val nn = min(30, n)
            val s0 = n - nn
            val xm = (nn - 1) / 2.0
            var ym = 0.0
            for (i in 0 until nn) ym += c[s0 + i]
            ym /= nn
            var num = 0.0
            var den = 0.0
            for (i in 0 until nn) {
                num += (i - xm) * (c[s0 + i] - ym)
                den += (i - xm) * (i - xm)
            }
            var mx = -1e18
            var mn = 1e18
            for (i in s0 until n) { mx = max(mx, hi[i]); mn = min(mn, lo[i]) }
            val frac = num / den * (nn - 1) / max(1e-9, mx - mn)
            return if (abs(frac) < 0.1) 0.0 else clamp(frac / 0.5)
        }

        fun rsi(): Double {
            if (n < 15) return 0.0
            var g = 0.0
            var l = 0.0
            for (i in n - 14 until n) {
                val d = c[i] - c[i - 1]
                if (d > 0) g += d else l -= d
            }
            val r = if (l == 0.0) 100.0 else 100 - 100 / (1 + g / l)
            return clamp((50 - r) / 25)
        }

        fun macd(): Double {
            if (n < 35) return 0.0
            val e12 = ema(c, 12)
            val e26 = ema(c, 26)
            val m = DoubleArray(n) { e12[it] - e26[it] }
            val sg = ema(m, 9)
            var mx = -1e18
            var mn = 1e18
            for (i in max(0, n - 60) until n) { mx = max(mx, hi[i]); mn = min(mn, lo[i]) }
            return clamp((m[n - 1] - sg[n - 1]) / (0.03 * max(1e-9, mx - mn)))
        }

        fun bb(): Double {
            if (n < 20) return 0.0
            var mean = 0.0
            for (i in n - 20 until n) mean += c[i]
            mean /= 20
            var v = 0.0
            for (i in n - 20 until n) v += (c[i] - mean) * (c[i] - mean)
            val sd = sqrt(v / 20)
            val z = if (sd == 0.0) 0.0 else (c[n - 1] - mean) / sd
            return clamp(-z / 2)
        }

        fun stoch(): Double {
            if (n < 14) return 0.0
            var hh = -1e18
            var ll = 1e18
            for (i in n - 14 until n) { hh = max(hh, hi[i]); ll = min(ll, lo[i]) }
            val k = if (hh == ll) 50.0 else (c[n - 1] - ll) / (hh - ll) * 100
            return clamp((50 - k) / 30)
        }

        return when (mode) {
            "trend" -> trend()
            "rsi" -> rsi()
            "macd" -> macd()
            "bb" -> bb()
            "stoch" -> stoch()
            else -> (trend() + rsi() + macd() + bb() + stoch()) / 5
        }
    }

    /** Время ставки: 1-3 свечи выбранного таймфрейма (сильнее сигнал, короче), ближайшее из стандартных. */
    fun expiry(tf: Int, conf: Int): Int {
        val bars = if (conf >= 70) 1 else if (conf >= 45) 2 else 3
        val want = max(1, tf) * bars
        val opts = intArrayOf(1, 2, 3, 5, 10, 15, 30, 60, 120, 240)
        var best = opts[0]
        for (o in opts) if (abs(o - want) < abs(best - want)) best = o
        return best
    }
}
