package com.example.camera

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Provides subtle, safe haptic/vibration feedback when a photo is captured.
 * Works across API 24–37+ and fails silently on devices without a vibration motor.
 */
object CaptureHaptics {

    private const val CAPTURE_VIBRATION_MS = 45L

    fun vibrateOnCapture(context: Context): Boolean = runCatching {
        val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(VibratorManager::class.java) ?: return false
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return false
        }
        if (!vibrator.hasVibrator()) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = VibrationEffect.createOneShot(
                CAPTURE_VIBRATION_MS,
                VibrationEffect.DEFAULT_AMPLITUDE,
            )
            vibrator.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(CAPTURE_VIBRATION_MS)
        }
        true
    }.getOrDefault(false)
}
