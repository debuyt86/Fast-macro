package com.example.macrohud

import rikka.shizuku.Shizuku

class FireHoldController {

    private var holdProcess: Process? = null

    @Synchronized
    fun startHold(x: Int, y: Int): Boolean {
        if (holdProcess != null) return true

        return try {
            holdProcess = Shizuku.newProcess(
                arrayOf(
                    "sh",
                    "-c",
                    "exec input swipe $x $y $x $y 60000"
                ),
                null,
                null
            )
            true
        } catch (e: Exception) {
            holdProcess = null
            false
        }
    }

    @Synchronized
    fun stopHold() {
        try {
            holdProcess?.destroy()
        } catch (_: Exception) {
        } finally {
            holdProcess = null
        }
    }
}
