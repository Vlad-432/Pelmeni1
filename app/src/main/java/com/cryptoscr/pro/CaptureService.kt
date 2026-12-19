package com.cryptoscr.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock

/** Foreground-сервис: держит захват экрана, анализирует кадры и обновляет иконку поверх экрана. */
class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: Overlay? = null
    private var lastRun = 0L
    private var pending: Image? = null

    private val thread = HandlerThread("capture").also { it.start() }
    private val handler = Handler(thread.looper)
    private val stopCb = object : MediaProjection.Callback() {
        override fun onStop() { stopSelf() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Сначала foreground (Android 14 требует этого до getMediaProjection)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("cap", "CryptoScr", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "cap")
            .setContentTitle("CryptoScr")
            .setContentText("Анализ экрана включён")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }

        if (projection != null) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra("data", Intent::class.java)
        else
            intent?.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)
        projection?.registerCallback(stopCb, handler)
        startCapture()

        overlay = Overlay(this).also { it.show() }
        Hub.overlay = overlay
        State.running = true
        return START_NOT_STICKY
    }

    // Поворот экрана: пересоздаём ридер под новый размер
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (projection != null) startCapture()
    }

    private fun startCapture() {
        val m = resources.displayMetrics
        val w = m.widthPixels
        val h = m.heightPixels
        reader?.close()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ onFrame(it) }, handler)
        reader = r
        val d = display
        if (d == null) {
            display = projection?.createVirtualDisplay(
                "cryptoscr", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler
            )
        } else {
            d.resize(w, h, m.densityDpi)
            d.surface = r.surface
        }
    }

    // Кадры приходят только при изменении экрана, поэтому последний держим и разбираем по таймеру
    private fun onFrame(rd: ImageReader) {
        val img = rd.acquireLatestImage() ?: return
        pending?.close()
        pending = img
        handler.removeCallbacks(process)
        val wait = 1500 - (SystemClock.elapsedRealtime() - lastRun)
        handler.postDelayed(process, if (wait > 0) wait else 0)
    }

    private val process = Runnable {
        val img = pending ?: return@Runnable
        pending = null
        try {
            lastRun = SystemClock.elapsedRealtime()
            val p = img.planes[0]
            val f = Analyzer.analyze(p.buffer, img.width, img.height, p.rowStride)
            State.chart = f.chart
            State.candles = f.n
            val ov = overlay
            if (!f.chart) {
                ov?.setStatus("∅", "График не найден (${f.n})")
            } else if (f.n < 100) {
                ov?.setStatus("…", "Мало свечей: ${f.n} из 100\nОтдалите график")
            } else {
                val web = Hub.web
                if (web == null) {
                    ov?.setStatus("!", "Откройте CryptoScr\nи не закрывайте его")
                } else {
                    web.post { web.evaluateJavascript("window.__csr&&window.__csr(${f.json},${f.n})", null) }
                }
            }
        } catch (_: Exception) {
        } finally {
            img.close()
        }
    }

    override fun onDestroy() {
        State.running = false
        State.chart = false
        handler.removeCallbacksAndMessages(null)
        pending?.close()
        pending = null
        overlay?.hide()
        Hub.overlay = null
        display?.release()
        reader?.close()
        projection?.unregisterCallback(stopCb)
        projection?.stop()
        thread.quitSafely()
        super.onDestroy()
    }
}
