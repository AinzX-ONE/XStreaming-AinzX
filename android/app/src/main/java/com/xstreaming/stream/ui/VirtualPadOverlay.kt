package com.xstreaming.stream.ui

import android.view.ViewConfiguration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.xstreaming.R
import com.xstreaming.core.ui.PadSkin
import com.xstreaming.core.ui.Palette
import com.xstreaming.gamepad.model.ButtonConfig
import com.xstreaming.gamepad.model.GamepadLayout
import com.xstreaming.gamepad.ui.GamepadArt
import com.xstreaming.gamepad.ui.PadButtonFace
import com.xstreaming.gamepad.ui.PadSkinPainter
import com.xstreaming.gamepad.ui.PadSkinPainters
import com.xstreaming.gamepad.ui.PadShape
import com.xstreaming.gamepad.ui.PadSkinSpec

private interface PadTouchHandler {
    fun down(id: Long, x: Float, y: Float, timeMs: Long)
    fun move(id: Long, x: Float, y: Float)
    fun up(id: Long, timeMs: Long)
    fun cancel()
}

private fun Modifier.padTouches(handler: PadTouchHandler): Modifier = pointerInput(handler) {
    try {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                for (change in event.changes) {
                    val id = change.id.value
                    when {
                        change.changedToDownIgnoreConsumed() ->
                            handler.down(id, change.position.x, change.position.y, change.uptimeMillis)
                        change.changedToUpIgnoreConsumed() -> handler.up(id, change.uptimeMillis)
                        change.pressed && change.position != change.previousPosition ->
                            handler.move(id, change.position.x, change.position.y)
                    }
                    change.consume()
                }
            }
        }
    } finally {
        handler.cancel()
    }
}

@Composable
internal fun VirtualPadOverlay(
    layout: List<ButtonConfig>,
    joystickMode: Int,
    looping: Set<String>,
    swipeAim: Boolean,
    latched: Set<String> = emptySet(),
    onPressIn: (String) -> Unit,
    onPressOut: (String) -> Unit,
    onStick: (right: Boolean, x: Float, y: Float) -> Unit,
    onStickPress: (right: Boolean, pressed: Boolean) -> Unit,
    onSwipe: (dx: Float, dy: Float) -> Unit,
    onSwipeEnd: () -> Unit,
    opacity: Float = DEFAULT_OPACITY,
    skin: PadSkin = PadSkin.STANDARD,
) {
    val free = joystickMode != 0
    val shown = layout.filter { it.isShown && !it.isKey }
    Box(Modifier.fillMaxSize()) {
        if (free) {
            shown.firstOrNull { it.name == ButtonConfig.LEFT_STICK }?.let {
                VirtualStick(
                    right = false,
                    radiusPx = FREE_LEFT_RADIUS,
                    handleRadiusPx = FREE_LEFT_HANDLE,
                    onStick = onStick,
                    onStickPress = onStickPress,
                    skin = skin,
                    modifier = Modifier.fillMaxWidth(0.5f).fillMaxHeight().align(Alignment.TopStart),
                )
            }
            shown.firstOrNull { it.name == ButtonConfig.RIGHT_STICK }?.let {
                VirtualStick(
                    right = true,
                    radiusPx = FREE_RIGHT_RADIUS,
                    handleRadiusPx = FREE_RIGHT_HANDLE,
                    onStick = onStick,
                    onStickPress = onStickPress,
                    skin = skin,
                    modifier = Modifier.fillMaxWidth(0.5f).fillMaxHeight().align(Alignment.TopEnd),
                )
            }
        }
        if (swipeAim) {
            shown.firstOrNull { it.name == GamepadLayout.SWIPE_AIM_NAME }?.let { pad ->
                SwipeAimPad(
                    modifier = Modifier
                        .offset(pad.x.dp, pad.y.dp)
                        .size((pad.width ?: DEFAULT_SWIPE_W).dp, (pad.height ?: DEFAULT_SWIPE_H).dp),
                    onSwipe = onSwipe,
                    onSwipeEnd = onSwipeEnd,
                )
            }
        }
        for (button in shown) {
            when {
                button.name == GamepadLayout.SWIPE_AIM_NAME -> Unit
                button.isStick -> if (!free) {
                    val socket = if (skin == PadSkin.STANDARD) {
                        Modifier
                            .clip(CircleShape)
                            .background(GFN_GLASS_BG)
                            .border(1.5.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                    } else {
                        Modifier
                    }
                    Box(
                        Modifier
                            .offset(button.x.dp, button.y.dp)
                            .size(FIXED_STICK_DP.dp)
                            .alpha(opacity)
                            .then(socket),
                    ) {
                        VirtualStick(
                            right = button.name == ButtonConfig.RIGHT_STICK,
                            radiusPx = FIXED_RADIUS,
                            handleRadiusPx = FIXED_HANDLE,
                            onStick = onStick,
                            onStickPress = onStickPress,
                            skin = skin,
                            fixedSocket = true,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                else -> PadButton(
                    button = button,
                    looping = button.name in looping,
                    latched = button.name in latched,
                    opacity = opacity,
                    skin = skin,
                    onPressIn = onPressIn,
                    onPressOut = onPressOut,
                )
            }
        }
    }
}

@Composable
private fun PadButton(
    button: ButtonConfig,
    looping: Boolean,
    latched: Boolean,
    opacity: Float,
    skin: PadSkin,
    onPressIn: (String) -> Unit,
    onPressOut: (String) -> Unit,
) {
    val name = button.name
    val scale = button.scale ?: 1.0
    val (w, h) = GamepadLayout.baseSize(name)
    var pressed by remember(name) { mutableStateOf(false) }
    val pressIn by rememberUpdatedState(onPressIn)
    val pressOut by rememberUpdatedState(onPressOut)
    val handler = remember(name) {
        object : PadTouchHandler {
            private val fingers = HashSet<Long>()

            override fun down(id: Long, x: Float, y: Float, timeMs: Long) {
                if (fingers.add(id) && fingers.size == 1) {
                    pressed = true
                    pressIn(name)
                }
            }

            override fun move(id: Long, x: Float, y: Float) = Unit

            override fun up(id: Long, timeMs: Long) {
                if (fingers.remove(id) && fingers.isEmpty()) {
                    pressed = false
                    pressOut(name)
                }
            }

            override fun cancel() {
                if (fingers.isEmpty()) return
                fingers.clear()
                pressed = false
                pressOut(name)
            }
        }
    }

    val lit = pressed || latched
    val gfnGlassModifier = if (skin == PadSkin.STANDARD) {
        val btnShape = when (PadSkinSpec.shape(name)) {
            PadShape.BAR -> RoundedCornerShape(((h * scale) * 0.32).dp)
            PadShape.DPAD -> RoundedCornerShape(((h * scale) * 0.24).dp)
            else -> CircleShape
        }
        val rimColor = if (lit) GFN_ACCENT else Color.White.copy(alpha = 0.22f)
        val fillColor = if (lit) GFN_ACCENT.copy(alpha = 0.22f) else GFN_GLASS_BG
        Modifier
            .clip(btnShape)
            .background(fillColor)
            .border(if (lit) 1.5.dp else 1.dp, rimColor, btnShape)
    } else {
        Modifier
    }

    Box(
        Modifier
            .offset(button.x.dp, button.y.dp)
            .size((w * scale).dp, (h * scale).dp)
            .scale(if (pressed) 0.93f else 1f)
            .alpha(if (lit) 0.95f else opacity)
            .then(gfnGlassModifier)
            .padTouches(handler),
    ) {
        val pressedArt = pressedDrawable(name)
        if (skin == PadSkin.STANDARD && lit && pressedArt != null) {
            Image(painter = painterResource(pressedArt), contentDescription = name, modifier = Modifier.fillMaxSize())
        } else {
            PadButtonFace(name = name, scale = scale, pressed = lit, skin = skin)
        }
        if (looping && GamepadLayout.isMacroButtonName(name)) {
            StateRing(name, scale, skin, GamepadArt.macroColor(name))
        } else if (latched) {
            StateRing(name, scale, skin, Palette.accent)
        }
    }
}

@Composable
private fun BoxScope.StateRing(name: String, scale: Double, skin: PadSkin, color: Color) {
    val (w, h) = GamepadLayout.baseSize(name)
    val shape = when (PadSkinSpec.shape(name)) {
        PadShape.BAR -> RoundedCornerShape(((h * scale) * 0.3).dp + RING_GAP)
        PadShape.DPAD -> if (skin == PadSkin.LINE) CircleShape else RoundedCornerShape(((h * scale) * 0.2).dp + RING_GAP)
        else -> CircleShape
    }
    Box(
        Modifier
            .align(Alignment.Center)
            .requiredSize((w * scale).dp + RING_GAP * 2, (h * scale).dp + RING_GAP * 2)
            .border(RING_WIDTH, color, shape),
    )
}

private val RING_GAP = 2.dp
private val RING_WIDTH = 3.dp

@Composable
private fun VirtualStick(
    right: Boolean,
    radiusPx: Float,
    handleRadiusPx: Float,
    onStick: (right: Boolean, x: Float, y: Float) -> Unit,
    onStickPress: (right: Boolean, pressed: Boolean) -> Unit,
    skin: PadSkin,
    modifier: Modifier,
    fixedSocket: Boolean = false,
) {
    val config = ViewConfiguration.get(LocalContext.current)
    val stick by rememberUpdatedState(onStick)
    val press by rememberUpdatedState(onStickPress)
    var drawn by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val handler = remember(right, radiusPx) {
        val tracker = StickTracker(radiusPx)
        val doubleTap = DoubleTapDetector(
            touchSlop = config.scaledTouchSlop.toFloat(),
            doubleTapSlop = config.scaledDoubleTapSlop.toFloat(),
            timeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
            longPressMs = ViewConfiguration.getLongPressTimeout().toLong(),
        )
        object : PadTouchHandler {
            private var stickPressed = false
            private var completedDouble = false

            private fun show(state: StickState) {
                val c = Offset(tracker.centerX, tracker.centerY)
                drawn = c to Offset(state.handleX, state.handleY)
                stick(right, state.x, state.y)
            }

            override fun down(id: Long, x: Float, y: Float, timeMs: Long) {
                val state = tracker.down(id, x, y) ?: return
                completedDouble = doubleTap.down(x, y, timeMs)
                show(state)
                if (completedDouble) {
                    stickPressed = true
                    press(right, true)
                }
            }

            override fun move(id: Long, x: Float, y: Float) {
                val state = tracker.move(id, x, y) ?: return
                doubleTap.move(x, y)
                show(state)
            }

            override fun up(id: Long, timeMs: Long) {
                if (!tracker.up(id)) return
                doubleTap.up(timeMs, completedDouble)
                release()
            }

            override fun cancel() {
                if (tracker.cancel()) release()
            }

            private fun release() {
                drawn = null
                stick(right, 0f, 0f)
                if (stickPressed) {
                    stickPressed = false
                    press(right, false)
                }
            }
        }
    }
    val base = painterResource(R.drawable.control_analog_stick_base)
    val knob = painterResource(R.drawable.control_analog_stick_handle)
    val skinPainter = PadSkinPainters.of(skin)
    Box(modifier.padTouches(handler)) {
        Canvas(Modifier.fillMaxSize()) {
            if (skinPainter != null) {
                drawSkinnedStick(skinPainter, drawn, radiusPx, handleRadiusPx, fixedSocket)
                return@Canvas
            }
            val (center, handle) = drawn ?: return@Canvas
            val outer = radiusPx + handleRadiusPx
            val knobCenter = Offset(center.x + handle.x * radiusPx, center.y + handle.y * radiusPx)
            drawCircle(
                color = GFN_GLASS_BG,
                radius = outer,
                center = center,
            )
            drawCircle(
                color = GFN_ACCENT.copy(alpha = 0.45f),
                radius = outer,
                center = center,
                style = Stroke(width = 3f),
            )
            drawPainterAt(base, center, outer)
            drawPainterAt(knob, knobCenter, handleRadiusPx)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSkinnedStick(
    painter: PadSkinPainter,
    drawn: Pair<Offset, Offset>?,
    radiusPx: Float,
    handleRadiusPx: Float,
    fixedSocket: Boolean,
) {
    if (fixedSocket) {
        val outer = size.minDimension / 2
        val capRadius = outer * PadSkinSpec.FIXED_CAP_FRACTION
        val travel = PadSkinSpec.fixedCapTravel(outer, capRadius)
        val handle = drawn?.second ?: Offset.Zero
        painter.stick(this, center, outer, Offset(center.x + handle.x * travel, center.y + handle.y * travel), capRadius, drawn != null)
        return
    }
    val (touch, handle) = drawn ?: return
    painter.stick(
        this,
        touch,
        radiusPx + handleRadiusPx,
        Offset(touch.x + handle.x * radiusPx, touch.y + handle.y * radiusPx),
        handleRadiusPx,
        active = true,
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPainterAt(
    painter: Painter,
    center: Offset,
    radius: Float,
) {
    translate(center.x - radius, center.y - radius) {
        with(painter) { draw(Size(radius * 2, radius * 2)) }
    }
}

@Composable
private fun SwipeAimPad(modifier: Modifier, onSwipe: (Float, Float) -> Unit, onSwipeEnd: () -> Unit) {
    val swipe by rememberUpdatedState(onSwipe)
    val end by rememberUpdatedState(onSwipeEnd)
    val handler = remember {
        object : PadTouchHandler {
            private var pointer: Long? = null
            private var lastX = 0f
            private var lastY = 0f

            override fun down(id: Long, x: Float, y: Float, timeMs: Long) {
                if (pointer != null) return
                pointer = id
                lastX = x
                lastY = y
            }

            override fun move(id: Long, x: Float, y: Float) {
                if (pointer != id) return
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                if (dx != 0f || dy != 0f) swipe(dx, dy)
            }

            override fun up(id: Long, timeMs: Long) {
                if (pointer != id) return
                pointer = null
                end()
            }

            override fun cancel() {
                if (pointer == null) return
                pointer = null
                end()
            }
        }
    }
    Box(modifier.padTouches(handler))
}

private fun pressedDrawable(name: String): Int? = when (name) {
    "LeftTrigger" -> R.drawable.control_button_lt_pressed
    "RightTrigger" -> R.drawable.control_button_rt_pressed
    "LeftShoulder" -> R.drawable.control_button_lb_pressed
    "RightShoulder" -> R.drawable.control_button_rb_pressed
    "A" -> R.drawable.control_button_a_pressed
    "B" -> R.drawable.control_button_b_pressed
    "X" -> R.drawable.control_button_x_pressed
    "Y" -> R.drawable.control_button_y_pressed
    "LeftThumb" -> R.drawable.control_button_left_joystick_down_pressed
    "RightThumb" -> R.drawable.control_button_right_joystick_down_pressed
    "View" -> R.drawable.control_button_view_pressed
    "Nexus" -> R.drawable.control_button_xbox_pressed
    "Menu" -> R.drawable.control_button_menu_pressed
    "DPadUp" -> R.drawable.control_button_up_pressed
    "DPadLeft" -> R.drawable.control_button_left_pressed
    "DPadDown" -> R.drawable.control_button_down_pressed
    "DPadRight" -> R.drawable.control_button_right_pressed
    else -> null
}

private const val DEFAULT_OPACITY = 0.78f
private val GFN_ACCENT = Color(0xFF76B900)
private val GFN_GLASS_BG = Color(0xFF10151C).copy(alpha = 0.42f)
private const val DEFAULT_SWIPE_W = 300.0
private const val DEFAULT_SWIPE_H = 260.0
private const val FIXED_STICK_DP = 120

private const val FREE_LEFT_RADIUS = 140f
private const val FREE_LEFT_HANDLE = 80f
private const val FREE_RIGHT_RADIUS = 150f
private const val FREE_RIGHT_HANDLE = 100f
private const val FIXED_RADIUS = 140f
private const val FIXED_HANDLE = 80f
