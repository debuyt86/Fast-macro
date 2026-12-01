package com.example.macrohud

import rikka.shizuku.Shizuku

class FireHoldController {

    private var isHolding = false
    private var holdX = 0
    private var holdY = 0

    @Synchronized
    fun startHold(x: Int, y: Int): Boolean {
        if (isHolding) return true

        return try {
            val process = Shizuku.newProcess(
                arrayOf(
                    "sh", "-c",
                    "input motionevent DOWN $x $y"
                ),
                null,
                null
            )

            val result = process.waitFor()
            if (result == 0) {
                holdX = x
                holdY = y
                isHolding = true
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun stopHold(): Boolean {
        if (!isHolding) return true

        return try {
            val process = Shizuku.newProcess(
                arrayOf(
                    "sh", "-c",
                    "input motionevent UP $holdX $holdY"
                ),
                null,
                null
            )

            val result = process.waitFor()
            isHolding = false
            result == 0
        } catch (e: Exception) {
            isHolding = false
            false
        }
    }
}
