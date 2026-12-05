package com.yujian.drive.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Low-distraction haptic vocabulary: one tap for L1, double for L2, alert for L4. */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    fun tap() {
        vibrate(longArrayOf(0, 45), -1)
    }

    fun doubleTap() {
        vibrate(longArrayOf(0, 40, 60, 40), -1)
    }

    fun alert() {
        vibrate(longArrayOf(0, 80, 70, 120, 70, 180), -1)
    }

    fun cancel() {
        vibrator?.cancel()
    }

    private fun vibrate(pattern: LongArray, repeat: Int) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createWaveform(pattern, repeat))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(pattern, repeat)
        }
    }
}
