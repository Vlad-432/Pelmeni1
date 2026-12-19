package com.cryptoscr.pro

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Находит свечи на кадре без привязки к цвету и собирает из них ряд open/high/low/close.
 * Сигнал считает не этот код, а сама страница приложения (calculateSignal), см. MainActivity.
 * Масштаб цены условный: подобран так, чтобы ATR был около 0.1% от цены 1000.
 */
object Analyzer {
    /** json = [[open,high,low,close],...] от старых свечей к новым */
    class Frame(val chart: Boolean, val n: Int, val json: String)

    private class Comp(val cx: Double, val y0: Int, val y1: Int, val cw: Int) {
        val h: Int get() = y1 - y0 + 1
        val mid: Double get() = (y0 + y1) / 2.0
    }

    private fun none(n: Int) = Frame(false, n, "")

    fun analyze(buf: ByteBuffer, w: Int, h: Int, stride: Int): Frame {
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

        // 11) тело свечи: строки, где «чернил» почти столько же, сколько в самой широкой (у пустых свечей это рамка)
        val op = DoubleArray(slots)
        val hiP = DoubleArray(slots)
        val loP = DoubleArray(slots)
        val cl = DoubleArray(slots)
        var prevClose = Double.NaN
        for (i in 0 until slots) {
            val xc = xmin + i * pFinal
            val xa = max(0, (xc - pFinal / 2).roundToInt())
            val xb = min(w - 1, max(xa, (xc + pFinal / 2).roundToInt() - 1))
            val yt = min(top[i] + kd, bot[i] - kd)
            val yb = max(top[i] + kd, bot[i] - kd)
            val rows = yb - yt + 1
            val cnt = IntArray(rows)
            var maxC = 0
            for (r in 0 until rows) {
                val base = (yt + r) * w
                var cn = 0
                for (x in xa..xb) if (ink[base + x]) cn++
                cnt[r] = cn
                if (cn > maxC) maxC = cn
            }
            var bt = yt
            var bb = yb
            if (maxC > 0) {
                val thr = max(1.0, 0.6 * maxC)
                var f = -1
                var l = -1
                for (r in 0 until rows) if (cnt[r] >= thr) { if (f < 0) f = r; l = r }
                if (f >= 0) { bt = yt + f; bb = yt + l }
            }
            // направление: по цвету (зелёная вверх, красная вниз), без цвета: открытие ближе к закрытию прошлой свечи
            var gN = 0
            var rN = 0
            var py = bt
            val step = max(1, (bb - bt) / 6)
            while (py <= bb) {
                val yN = min(h - 1, py * ky + ky / 2)
                for (x in xa..xb) {
                    if (!ink[py * w + x]) continue
                    val q = yN * stride + x * 4
                    val pr = buf.get(q).toInt() and 255
                    val pg = buf.get(q + 1).toInt() and 255
                    val pb = buf.get(q + 2).toInt() and 255
                    if (pg > 110 && pg > pr + 40 && pg >= pb - 10) gN++
                    else if (pr > 150 && pr > pg + 60 && pr > pb + 40) rN++
                }
                py += step
            }
            val up = when {
                gN >= 2 && gN > rN * 1.5 -> true
                rN >= 2 && rN > gN * 1.5 -> false
                prevClose.isNaN() -> true
                else -> abs(-bb - prevClose) <= abs(-bt - prevClose)
            }
            val bodyHi = -bt.toDouble()
            val bodyLo = -bb.toDouble()
            op[i] = if (up) bodyLo else bodyHi
            cl[i] = if (up) bodyHi else bodyLo
            hiP[i] = -yt.toDouble()
            loP[i] = -yb.toDouble()
            prevClose = cl[i]
        }

        // условный масштаб цены: ATR примерно 0.1% от цены 1000
        var sumTr = 0.0
        var cntTr = 0
        for (i in max(1, slots - 14) until slots) {
            sumTr += max(hiP[i] - loP[i], max(abs(hiP[i] - cl[i - 1]), abs(loP[i] - cl[i - 1])))
            cntTr++
        }
        val atrPx = if (cntTr > 0 && sumTr > 0) sumTr / cntTr else 1.0
        val ref = cl[slots - 1]
        fun px(v: Double) = 1000.0 + (v - ref) / atrPx

        val from = max(0, slots - 260)
        val sb = StringBuilder("[")
        for (i in from until slots) {
            if (i > from) sb.append(',')
            sb.append('[').append(px(op[i])).append(',').append(px(hiP[i])).append(',')
                .append(px(loP[i])).append(',').append(px(cl[i])).append(']')
        }
        sb.append(']')
        return Frame(true, slots, sb.toString())
    }

    private fun link(a: Comp, b: Comp, sy: Double): Boolean =
        abs(b.mid - a.mid) <= 1.2 * max(a.h, b.h) + 4 * sy
}
