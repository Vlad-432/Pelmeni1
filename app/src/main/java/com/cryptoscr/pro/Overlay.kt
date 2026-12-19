package com.cryptoscr.pro

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/**
 * Плавающая иконка поверх всех приложений: тап раскрывает/сворачивает, перетаскивание двигает.
 * Фон тёмный, текст белый: цветных пикселей нет, поэтому оверлей не попадает в анализ как свечи.
 */
class Overlay(ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val tv = TextView(ctx)
    private var expanded = false
    private var shortText = "…"
    private var longText = "Ожидание кадра"
    private var attached = false

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; x = 20; y = 300 }

    fun show() = ui.post {
        tv.setTextColor(Color.WHITE)
        tv.textSize = 15f
        tv.setPadding(32, 22, 32, 22)
        tv.background = GradientDrawable().apply {
            setColor(0xCC202020.toInt())
            cornerRadius = 60f
        }
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val ox = (e.rawX - dx).toInt()
                    val oy = (e.rawY - dy).toInt()
                    if (abs(ox) > 12 || abs(oy) > 12) moved = true
                    if (moved) { lp.x = sx + ox; lp.y = sy + oy; wm.updateViewLayout(tv, lp) }
                }
                MotionEvent.ACTION_UP -> if (!moved) { expanded = !expanded; render() }
            }
            true
        }
        render()
        wm.addView(tv, lp)
        attached = true
    }

    private val names = mapOf(
        "combo" to "Комбинированная", "trend" to "Тренд", "rsi" to "RSI",
        "macd" to "MACD", "bb" to "Боллинджер", "stoch" to "Стохастик"
    )

    fun update(r: Analyzer.Result) = ui.post {
        val e = "${r.exp} мин"
        shortText = when {
            !r.chart -> "∅"
            r.signal == "BUY" -> "▲ $e"
            r.signal == "SELL" -> "▼ $e"
            else -> "•"
        }
        val head = if (r.chart) "Вижу график · свечей ≈${r.n}" else "График не найден (${r.n})"
        val line = when {
            !r.chart -> ""
            r.signal == "BUY" -> "\n▲ ВВЕРХ на $e · ${r.conf}%"
            r.signal == "SELL" -> "\n▼ ВНИЗ на $e · ${r.conf}%"
            else -> "\nЖдать · ${r.conf}%"
        }
        longText = head + line + "\n${names[State.mode] ?: "Комбинированная"} · свеча ${State.tf} мин"
        render()
    }

    fun hide() = ui.post {
        if (attached) {
            try { wm.removeView(tv) } catch (_: Exception) {}
            attached = false
        }
    }

    private fun render() {
        tv.text = if (expanded) longText else shortText
    }
}
