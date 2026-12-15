package com.xstreaming.gamepad.model

import com.google.gson.JsonObject
import kotlin.math.roundToLong

/**
 * Port of features/controller-customization/lib/gamepadLayout.ts and
 * virtualMacro.ts: the touch-controller layout model shared by the editor
 * and the in-game overlay. Positions are top-left, in dp of the play surface
 * (RN's logical pixels), exactly as the RN app stores them.
 */
data class ButtonConfig(
    val name: String,
    val x: Double,
    val y: Double,
    val scale: Double? = null,
    val show: Boolean? = null,
    val width: Double? = null,
    val height: Double? = null,
    val turbo: Boolean? = null,
    val holdToggle: Boolean? = null,
    val macroSteps: List<MacroStep>? = null,
    val kind: String? = null,
    val keyVk: Int? = null,
    val keyLabel: String? = null,
    val macroLoopEnabled: Boolean? = null,
    val macroLoopIntervalMs: Int? = null,
    val raw: JsonObject? = null,
) {
    val isShown: Boolean get() = show ?: true
    val isKey: Boolean get() = kind == KIND_KEY
    val isStick: Boolean get() = name == LEFT_STICK || name == RIGHT_STICK

    companion object {
        const val KIND_KEY = "key"
        const val LEFT_STICK = "LeftStick"
        const val RIGHT_STICK = "RightStick"
    }
}

data class MacroStep(
    val type: String = TYPE_BUTTONS,
    val buttons: List<String> = listOf("A"),
    val stick: String = "left",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val durationMs: Int = 80,
    val waitAfterMs: Int = 0,
) {
    val isStick: Boolean get() = type == TYPE_STICK

    companion object {
        const val TYPE_BUTTONS = "buttons"
        const val TYPE_STICK = "stick"
    }
}

object GamepadLayout {
    const val SWIPE_AIM_NAME = "SwipeAim"
    const val SWIPE_AIM_MIN = 80.0
    const val SNAP_GRID = 20.0

    val MACRO_BUTTON_NAMES: List<String> = listOf("Macro1", "Macro2", "Macro3")

    val MACRO_ALLOWED_BUTTONS: List<String> = listOf(
        "A", "B", "X", "Y",
        "LeftShoulder", "RightShoulder", "LeftTrigger", "RightTrigger",
        "View", "Menu", "LeftThumb", "RightThumb",
        "DPadUp", "DPadDown", "DPadLeft", "DPadRight",
        "Nexus",
    )

    const val DEFAULT_MACRO_LOOP_INTERVAL_MS = 500

    fun isMacroButtonName(name: String?): Boolean = name != null && name in MACRO_BUTTON_NAMES

    fun baseSize(name: String): Pair<Double, Double> = when {
        name == "A" || name == "B" || name == "X" || name == "Y" -> 60.0 to 60.0
        name.contains("DPad") -> 70.0 to 70.0
        isMacroButtonName(name) -> 60.0 to 60.0
        else -> 50.0 to 50.0
    }

    fun snapToGrid(value: Double, grid: Double = SNAP_GRID): Double = jsRound(value / grid) * grid

    fun snapCenterToGrid(
        left: Double,
        top: Double,
        width: Double,
        height: Double,
        grid: Double = SNAP_GRID,
    ): Pair<Double, Double> =
        (snapToGrid(left + width / 2, grid) - width / 2) to (snapToGrid(top + height / 2, grid) - height / 2)

    fun defaultSwipePad(width: Double, height: Double): ButtonConfig = ButtonConfig(
        name = SWIPE_AIM_NAME,
        x = jsRound(width * 0.5),
        y = jsRound(height * 0.2),
        width = jsRound(width * 0.42),
        height = jsRound(height * 0.55),
        show = true,
    )

    fun ensureSwipePad(buttons: List<ButtonConfig>, fallback: ButtonConfig): List<ButtonConfig> =
        if (buttons.any { it.name == SWIPE_AIM_NAME }) buttons else buttons + fallback

    fun defaultMacroButtons(width: Double, height: Double): List<ButtonConfig> {
        val startX = width * 0.5 - 88.0
        return MACRO_BUTTON_NAMES.mapIndexed { index, name ->
            ButtonConfig(
                name = name,
                x = jsRound(startX + index * 64.0),
                y = 66.0,
                scale = 0.85,
                show = true,
            )
        }
    }

    fun ensureMacroButtons(buttons: List<ButtonConfig>, fallback: List<ButtonConfig>): List<ButtonConfig> {
        var next = buttons
        val legacy = next.indexOfFirst { it.name == "Macro" }
        if (legacy != -1 && next.none { it.name == "Macro1" }) {
            next = next.mapIndexed { i, b -> if (i == legacy) b.copy(name = "Macro1") else b }
        }
        val missing = fallback.filter { f -> next.none { it.name == f.name } }
        return if (missing.isEmpty()) next else next + missing
    }

    /**
     * GeForce NOW-inspired symmetrical ergonomic layout:
     * - Top-center utility bar (View / Nexus / Menu) clear of bottom navigation gestures
     * - Symmetrical LT/LB and RT/RB shoulder arcs
     * - Balanced thumb-arc D-Pad and ABXY diamond
     * - Symmetrical L3/R3 inner buttons and analog stick zones
     */
    fun buildDefault(width: Double, height: Double): List<ButtonConfig> {
        val centerX = width * 0.5
        val viewLeft = jsRound(centerX - 88.0)
        val nexusLeft = jsRound(centerX - 25.0)
        val menuLeft = jsRound(centerX + 38.0)

        val dpadCenterX = 88.0
        val dpadCenterY = height - 138.0

        val abxyCenterX = width - 122.0
        val abxyCenterY = height - 138.0

        fun b(name: String, x: Double, y: Double, scale: Double? = 1.0) =
            ButtonConfig(name = name, x = jsRound(x), y = jsRound(y), scale = scale, show = true)

        return listOf(
            b("LeftTrigger", 26.0, 26.0, 1.06),
            b("RightTrigger", width - 80.0, 26.0, 1.06),
            b("LeftShoulder", 26.0, 90.0, 1.04),
            b("RightShoulder", width - 80.0, 90.0, 1.04),

            b("Y", abxyCenterX, abxyCenterY - 54.0, 1.02),
            b("A", abxyCenterX, abxyCenterY + 54.0, 1.02),
            b("X", abxyCenterX - 54.0, abxyCenterY, 1.02),
            b("B", abxyCenterX + 54.0, abxyCenterY, 1.02),

            b("LeftThumb", 205.0, height - 74.0, 0.95),
            b("RightThumb", width - 255.0, height - 74.0, 0.95),

            b("View", viewLeft, 16.0, 0.9),
            b("Nexus", nexusLeft, 16.0, 0.92),
            b("Menu", menuLeft, 16.0, 0.9),

            b("DPadUp", dpadCenterX, dpadCenterY - 50.0, null),
            b("DPadLeft", dpadCenterX - 50.0, dpadCenterY, null),
            b("DPadDown", dpadCenterX, dpadCenterY + 50.0, null),
            b("DPadRight", dpadCenterX + 50.0, dpadCenterY, null),

            b(ButtonConfig.LEFT_STICK, 195.0, height - 168.0, null),
            b(ButtonConfig.RIGHT_STICK, width - 255.0, height - 168.0, null),
        ) + defaultMacroButtons(width, height) + defaultSwipePad(width, height)
    }

    fun resolve(saved: List<ButtonConfig>?, width: Double, height: Double): List<ButtonConfig> {
        if (saved == null) return buildDefault(width, height)
        val withMacro = ensureMacroButtons(saved, defaultMacroButtons(width, height))
        return ensureSwipePad(withMacro, defaultSwipePad(width, height))
    }

    fun normalizeLoopIntervalMs(value: Number?): Int {
        val d = value?.toDouble() ?: return DEFAULT_MACRO_LOOP_INTERVAL_MS
        if (d.isNaN() || d.isInfinite()) return DEFAULT_MACRO_LOOP_INTERVAL_MS
        return jsRound(d).coerceIn(0.0, 10000.0).toInt()
    }

    private fun normalizeAxis(value: Double?): Double {
        if (value == null || value.isNaN() || value.isInfinite()) return 0.0
        return (jsRound(value * 100) / 100).coerceIn(-1.0, 1.0)
    }

    fun normalizeStep(step: MacroStep, fallbackButton: String = "A"): MacroStep =
        normalizeStepFields(
            type = step.type,
            buttons = step.buttons,
            stick = step.stick,
            x = step.x,
            y = step.y,
            durationMs = step.durationMs.toDouble(),
            waitAfterMs = step.waitAfterMs.toDouble(),
            fallbackButton = fallbackButton,
        )

    fun normalizeStepFields(
        type: String?,
        buttons: List<String>?,
        stick: String?,
        x: Double?,
        y: Double?,
        durationMs: Double?,
        waitAfterMs: Double?,
        fallbackButton: String = "A",
    ): MacroStep {
        val allowed = buttons.orEmpty().filter { it in MACRO_ALLOWED_BUTTONS }.distinct()
        return MacroStep(
            type = if (type == MacroStep.TYPE_STICK) MacroStep.TYPE_STICK else MacroStep.TYPE_BUTTONS,
            buttons = allowed.ifEmpty { listOf(fallbackButton) },
            stick = if (stick == "right") "right" else "left",
            x = normalizeAxis(x),
            y = normalizeAxis(y),
            durationMs = durationMs?.takeIf { !it.isNaN() && !it.isInfinite() }
                ?.let { jsRound(it).coerceIn(30.0, 5000.0).toInt() } ?: 80,
            waitAfterMs = waitAfterMs?.takeIf { !it.isNaN() && !it.isInfinite() }
                ?.let { jsRound(it).coerceIn(0.0, 3000.0).toInt() } ?: 0,
        )
    }

    fun jsRound(value: Double): Double = Math.floor(value + 0.5)

    internal fun isWhole(value: Double): Boolean =
        !value.isNaN() && !value.isInfinite() && value == value.roundToLong().toDouble() &&
            Math.abs(value) < 9.0E15
}
