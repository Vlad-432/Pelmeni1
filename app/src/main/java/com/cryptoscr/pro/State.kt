package com.cryptoscr.pro

/** Общее состояние: его пишет сервис и интерфейс, читают оверлей и страница. */
object State {
    @Volatile var running = false
    @Volatile var chart = false
    @Volatile var signal = "WAIT"
    @Volatile var conf = 0
    @Volatile var candles = 0
    @Volatile var exp = 0
    // настройки из интерфейса: вид анализа и таймфрейм свечей на графике (мин)
    @Volatile var mode = "combo"
    @Volatile var tf = 1

    fun json() =
        """{"running":$running,"chart":$chart,"signal":"$signal","conf":$conf,"candles":$candles,"exp":$exp}"""
}
