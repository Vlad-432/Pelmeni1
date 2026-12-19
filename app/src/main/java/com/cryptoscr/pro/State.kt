package com.cryptoscr.pro

import android.webkit.WebView

/** Общее состояние: его пишут сервис и страница, читают оверлей и интерфейс. */
object State {
    @Volatile var running = false
    @Volatile var chart = false
    @Volatile var signal = "WAIT"
    @Volatile var conf = 0
    @Volatile var candles = 0
    @Volatile var exp = 0

    fun json() =
        """{"running":$running,"chart":$chart,"signal":"$signal","conf":$conf,"candles":$candles,"exp":$exp}"""
}

/** Связка сервиса со страницей приложения: страница считает сигнал, оверлей его показывает. */
object Hub {
    @Volatile var web: WebView? = null
    @Volatile var overlay: Overlay? = null
}
