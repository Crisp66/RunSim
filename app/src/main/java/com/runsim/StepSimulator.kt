package com.runsim

import android.os.Handler
import android.os.Looper

class StepSimulator(private val cadence: Int, private val onStep: () -> Unit) {

    private val handler = Handler(Looper.getMainLooper())
    private val intervalMs: Long = if (cadence > 0) (60000L / cadence) else 0L

    @Volatile
    private var running = false

    private val runnable = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                onStep()
            } catch (_: Throwable) {
            }
            if (intervalMs > 0) {
                handler.postDelayed(this, intervalMs)
            }
        }
    }

    fun start() {
        if (running || intervalMs <= 0) return
        running = true
        handler.post(runnable)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(runnable)
    }

    fun isRunning(): Boolean = running
}
