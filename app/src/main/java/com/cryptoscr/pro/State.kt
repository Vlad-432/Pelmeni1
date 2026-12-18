package com.cryptoscr.pro

/** Общее состояние: его пишет сервис, читает интерфейс через Native.state(). */
object State {
    @Volatile var running = false
    @Volatile var chart = false
    @Volatile var signal = "WAIT"
    @Volatile var conf = 0
    @Volatile var candles = 0

    fun json() =
        """{"running":$running,"chart":$chart,"signal":"$signal","conf":$conf,"candles":$candles}"""
}
