package com.kryptos.android.keyboard

import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
import com.kryptos.android.signal.AppSettingsStore.Vibration

object KeyHaptics {

    enum class Playback { PRIMITIVE, EFFECT, PULSE, FEEDBACK }

    class Primitive(val id: Int, val scale: Float)

    class Pulse(val millis: Long, val amplitude: Int)

    fun playback(sdk: Int, primitives: Boolean, tunedEffects: Boolean, amplitude: Boolean): Playback = when {
        sdk >= 31 && primitives -> Playback.PRIMITIVE
        sdk >= 30 && tunedEffects -> Playback.EFFECT
        amplitude -> Playback.PULSE
        sdk >= 29 -> Playback.EFFECT
        else -> Playback.FEEDBACK
    }

    fun primitive(level: Vibration): Primitive = when (level) {
        Vibration.LIGHT -> Primitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f)
        Vibration.MEDIUM -> Primitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f)
        Vibration.STRONG -> Primitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f)
    }

    fun effect(level: Vibration): Int = when (level) {
        Vibration.LIGHT -> VibrationEffect.EFFECT_TICK
        Vibration.MEDIUM -> VibrationEffect.EFFECT_CLICK
        Vibration.STRONG -> VibrationEffect.EFFECT_HEAVY_CLICK
    }

    fun pulse(level: Vibration): Pulse = when (level) {
        Vibration.LIGHT -> Pulse(8L, 110)
        Vibration.MEDIUM -> Pulse(12L, 165)
        Vibration.STRONG -> Pulse(22L, 235)
    }

    fun feedback(level: Vibration): Int = when (level) {
        Vibration.LIGHT -> HapticFeedbackConstants.CLOCK_TICK
        Vibration.MEDIUM -> HapticFeedbackConstants.KEYBOARD_TAP
        Vibration.STRONG -> HapticFeedbackConstants.LONG_PRESS
    }
}
