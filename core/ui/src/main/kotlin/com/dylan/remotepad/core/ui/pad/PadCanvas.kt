package com.dylan.remotepad.core.ui.pad

import android.os.SystemClock
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.StickDpadMode
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.TogglePill
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.input.layout.skinKey
import com.dylan.remotepad.core.input.touch.DpadDirection
import com.dylan.remotepad.core.input.touch.PadVisual
import com.dylan.remotepad.core.ui.components.RpMicIcon
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 畫布送給引擎的 pointer 事件（像素座標、uptime 毫秒）。 */
sealed interface PadPointerEvent {
    val id: Int
    val timeMs: Long

    data class Down(override val id: Int, val x: Float, val y: Float, override val timeMs: Long) : PadPointerEvent
    data class Move(override val id: Int, val x: Float, val y: Float, override val timeMs: Long) : PadPointerEvent
    data class Up(override val id: Int, override val timeMs: Long) : PadPointerEvent
    data class Cancel(override val id: Int, override val timeMs: Long) : PadPointerEvent
}

/**
 * 按鍵名稱不翻譯（01 §8）。
 *
 * [isPs5] 決定 [PadControlKind.SHARE] 那顆印什麼：PS5 的 DualSense 上那顆叫 CREATE，
 * PS4 的 DualShock 4 才是 SHARE。以前一律印 SHARE，PS5 使用者在畫面上找不到 CREATE
 * （實機回饋 一-2）。世代資訊由呼叫端給，core-ui 不去猜。
 */
object PadLabels {
    fun of(kind: PadControlKind, isPs5: Boolean = true): String = when (kind) {
        PadControlKind.L1 -> "L1"
        PadControlKind.R1 -> "R1"
        PadControlKind.L2 -> "L2"
        PadControlKind.R2 -> "R2"
        PadControlKind.L3 -> "L3"
        PadControlKind.R3 -> "R3"
        PadControlKind.OPTIONS -> "OPTIONS"
        PadControlKind.SHARE -> if (isPs5) "CREATE" else "SHARE"
        PadControlKind.PS -> "PS"
        PadControlKind.MIC -> "MIC"
        PadControlKind.STICK_LEFT -> "L"
        PadControlKind.STICK_RIGHT -> "R"
        PadControlKind.STEERING -> "SETIR"
        PadControlKind.STEER_LEFT -> "BELOK KIRI"
        PadControlKind.STEER_RIGHT -> "BELOK KANAN"
        else -> kind.name
    }

    /** 合體控件的切換膠囊印的字：印的是「點下去會變成什麼」，不是現在是什麼（15 §2.5）。 */
    fun togglePill(mode: StickDpadMode): String = when (mode) {
        StickDpadMode.STICK -> "D-PAD"
        StickDpadMode.DPAD -> "STICK"
    }
}

/**
 * 以 core-ui 的手柄元件畫出一套佈局，並把 pointer 事件交給呼叫端（通常是引擎）。
 *
 * 命中判定不在這裡做：[onPointer] 回 true 代表事件被吃掉，false 則留給上層的疊層按鈕。
 * 編輯器用 [selectedIndex] 畫選取框、[showHidden] 顯示被隱藏的控件。
 */
@Composable
fun PadCanvas(
    layout: PadLayout,
    visual: PadVisual,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    onCanvasSize: (width: Float, height: Float) -> Unit = { _, _ -> },
    onPointer: ((PadPointerEvent) -> Boolean)? = null,
    selectedIndex: Int? = null,
    showHidden: Boolean = false,
    isPs5: Boolean = true,
    /** Layout Editor: area SWIPE digambar dengan garis batas dan label walau opasitasnya 0. */
    editorMode: Boolean = false,
) {
    val density = LocalDensity.current
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { ButtonSkins.load(appContext) }
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    // 畫布尺寸必須是狀態：onSizeChanged 發生在佈局階段，用普通變數存下來不會觸發重組，
    // 控件會全部以 0 尺寸畫在左上角（等於整個畫布空白）。
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                if (it != canvasSize) {
                    canvasSize = it
                    onCanvasSize(it.width.toFloat(), it.height.toFloat())
                }
            }
            .then(
                if (onPointer != null) {
                    Modifier.pointerInput(onPointer) {
                        // 還按著的 pointer：手勢被上層接管、或畫布離開組合時要放掉，不留卡住的按鍵。
                        val active = HashSet<Int>()
                        try {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    for (change in event.changes) {
                                        val id = change.id.value.toInt()
                                        // 一定要逐根手指判定：event.type 講的是整個事件，
                                        // 拿它當某一根的狀態，多指時會把還按著的手指誤判成放開，
                                        // 該手指的後續 move 就再也送不進引擎（按鍵看起來不支援並發）。
                                        val consumed = when {
                                            !change.pressed && change.previousPressed -> {
                                                active -= id
                                                onPointer(PadPointerEvent.Up(id, change.uptimeMillis))
                                            }

                                            change.pressed && !change.previousPressed ->
                                                onPointer(
                                                    PadPointerEvent.Down(id, change.position.x, change.position.y, change.uptimeMillis),
                                                ).also { if (it) active += id }

                                            change.pressed ->
                                                onPointer(
                                                    PadPointerEvent.Move(id, change.position.x, change.position.y, change.uptimeMillis),
                                                )

                                            else -> false
                                        }
                                        // 沒命中控件的手指不吃事件，長按呼出面板才有機會成立。
                                        if (consumed) change.consume()
                                    }
                                }
                            }
                        } finally {
                            val now = SystemClock.uptimeMillis()
                            for (id in active) onPointer(PadPointerEvent.Cancel(id, now))
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val w = canvasSize.width.toFloat()
        val h = canvasSize.height.toFloat()
        if (w <= 0f || h <= 0f) return@Box
        // Area SWIPE digambar paling dulu (lapisan paling belakang) supaya tombol tetap di atasnya;
        // sortedBy stabil, jadi urutan kontrol lain tidak berubah.
        val drawOrder = layout.controls.indices.sortedBy { if (layout.controls[it].isSwipeZone) 0 else 1 }
        drawOrder.forEach { index ->
            val spec = layout.controls[index]
            if (!spec.visible && !showHidden) return@forEach
            val box = spec.boxIn(w, h)
            val pressed = index in visual.pressed
            val hiddenAlpha = if (spec.visible) 1f else 0.35f
            val stickOffset = visual.stickOffsets[index]
            // FOLLOW 模式的搖桿環跟著原點走
            val originX = stickOffset?.originU?.let { it * w } ?: box.centerX
            val originY = stickOffset?.originV?.let { it * h } ?: box.centerY
            val left = if (spec.kind.isStick && spec.params.stickMode == StickMode.FOLLOW) originX - box.halfWidth else box.left
            val top = if (spec.kind.isStick && spec.params.stickMode == StickMode.FOLLOW) originY - box.halfHeight else box.top

            Box(
                modifier = Modifier
                    .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                    .size(width = with(density) { box.width.toDp() }, height = with(density) { box.height.toDp() })
                    .graphicsLayer {
                        // Di editor outline area SWIPE harus tetap terlihat walau opacity 0.
                        val controlAlpha = if (spec.isSwipeZone && editorMode) 1f else spec.opacity
                        this.alpha = controlAlpha * alpha * hiddenAlpha
                    }
                    .then(
                        if (selectedIndex == index) {
                            val selection = if (colors.hasAccent) colors.accent else colors.primaryBright
                            Modifier.border(shapes.focusWidth, selection, shapes.small)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                ControlView(
                    spec,
                    index,
                    visual,
                    pressed,
                    boxWidth = with(density) { box.width.toDp() },
                    boxHeight = with(density) { box.height.toDp() },
                    isPs5 = isPs5,
                    editorMode = editorMode,
                )
            }
        }
    }
}

@Composable
private fun ControlView(
    spec: PadControlSpec,
    index: Int,
    visual: PadVisual,
    pressed: Boolean,
    boxWidth: Dp,
    boxHeight: Dp,
    isPs5: Boolean,
    editorMode: Boolean,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    if (spec.isSwipeZone) {
        val zoneSkin = ButtonSkins.get(spec.params.skinId)
        if (zoneSkin != null) {
            SkinImage(zoneSkin, "SWIPE", pressed = false)
        } else {
            SwipeZoneView(spec, pressed, editorMode)
        }
        return
    }
    if (spec.kind.isStick) {
        // Joystick: gambar dasar (kunci biasa) + gambar bulatan yang ikut bergerak (kunci + _KNOB)
        val stickBase = ButtonSkins.get(spec.params.skinId)
        val stickKnob = ButtonSkins.get(spec.params.skinId + ButtonSkins.KNOB_SUFFIX)
        if (stickBase != null || stickKnob != null) {
            val stickOffset = visual.stickOffsets[index]
            SkinnedStick(
                base = stickBase,
                knob = stickKnob,
                offset = Offset(stickOffset?.x ?: 0f, stickOffset?.y ?: 0f),
                size = boxWidth,
            )
            return
        }
    } else if (spec.kind != PadControlKind.STICK_DPAD_TOGGLE && spec.kind != PadControlKind.STEERING) {
        val skin = ButtonSkins.get(spec.params.skinId)
        if (skin != null) {
            SkinImage(skin, PadLabels.of(spec.kind, isPs5), pressed = pressed && spec.kind != PadControlKind.TOUCHPAD)
            return
        }
    }
    when (spec.kind) {
        PadControlKind.FACE_CROSS -> FaceButton(PadSymbol.CROSS, pressed, size = boxWidth, contentDescription = "Cross")
        PadControlKind.FACE_MOON -> FaceButton(PadSymbol.MOON, pressed, size = boxWidth, contentDescription = "Circle")
        PadControlKind.FACE_BOX -> FaceButton(PadSymbol.BOX, pressed, size = boxWidth, contentDescription = "Square")
        PadControlKind.FACE_PYRAMID -> FaceButton(PadSymbol.PYRAMID, pressed, size = boxWidth, contentDescription = "Triangle")

        PadControlKind.DPAD -> DPad(pressedDirections = visual.directionsAt(index), size = boxWidth)

        // 合體控件（15 §2.5）：同一個圓，依模式畫搖桿或十字鍵，下緣疊一顆切換膠囊。
        // 模式看 visual 而不是 spec：切換是引擎內部的事，上層存檔那一份不會即時跟著變。
        PadControlKind.STICK_DPAD_TOGGLE -> {
            val mode = visual.toggleModes[index] ?: spec.params.toggleMode
            Box(modifier = Modifier.fillMaxSize()) {
                val skinId = spec.params.skinId
                val dpadSkin = ButtonSkins.get(skinId + ButtonSkins.DPAD_SUFFIX)
                val base = ButtonSkins.get(skinId)
                val knob = ButtonSkins.get(skinId + ButtonSkins.KNOB_SUFFIX)
                val offset = visual.stickOffsets[index]
                if (mode == StickDpadMode.DPAD) {
                    if (dpadSkin != null) {
                        SkinImage(dpadSkin, "D-PAD", pressed = visual.directionsAt(index).isNotEmpty())
                    } else {
                        DPad(pressedDirections = visual.directionsAt(index), size = boxWidth)
                    }
                } else if (base != null || knob != null) {
                    SkinnedStick(base, knob, Offset(offset?.x ?: 0f, offset?.y ?: 0f), boxWidth)
                } else {
                    Stick(
                        offset = Offset(offset?.x ?: 0f, offset?.y ?: 0f),
                        pressed = false,
                        size = boxWidth,
                        knobSize = boxWidth * 0.42f,
                        contentDescription = PadLabels.of(spec.kind, isPs5),
                    )
                }
                TogglePillView(
                    mode = mode,
                    skin = ButtonSkins.get(skinId + ButtonSkins.PILL_SUFFIX),
                    width = boxWidth * TogglePill.WIDTH_RATIO,
                    height = boxHeight * TogglePill.HEIGHT_RATIO,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = boxHeight * TogglePill.BOTTOM_INSET_RATIO),
                )
            }
        }

        PadControlKind.L1, PadControlKind.R1, PadControlKind.L2, PadControlKind.R2 ->
            ShoulderButton(label = PadLabels.of(spec.kind, isPs5), pressed = pressed, width = boxWidth, height = boxHeight)

        // L3／R3 是圓鍵但一定要看得出是哪一顆：以前圓鍵一律不畫字，畫面上只剩兩個一樣的空圓
        // （實機回饋 一-2）。標籤短，autoSize 在圓鍵直徑裡放得下。
        PadControlKind.L3, PadControlKind.R3 ->
            SmallButton(
                label = PadLabels.of(spec.kind, isPs5),
                pressed = pressed,
                round = true,
                showLabel = true,
                width = boxWidth,
                height = boxHeight,
            )

        // MIC 畫麥克風圖示而不是「MIC」三個字：回饋原話是「觸控板上方的按鈕是什麼？」
        // （一-4），一顆空白圓答不出來，圖示比縮到 6sp 的英文縮寫好認。
        PadControlKind.MIC ->
            SmallButton(
                label = PadLabels.of(spec.kind, isPs5),
                pressed = pressed,
                round = true,
                width = boxWidth,
                height = boxHeight,
                icon = { color, size -> RpMicIcon(color = color, size = size) },
            )

        // PS 鍵維持現狀（不畫字）：它的位置與大小本來就是 PS 手柄的既定語彙
        PadControlKind.PS ->
            SmallButton(label = PadLabels.of(spec.kind, isPs5), pressed = pressed, round = true, width = boxWidth, height = boxHeight)

        PadControlKind.OPTIONS, PadControlKind.SHARE ->
            SmallButton(label = PadLabels.of(spec.kind, isPs5), pressed = pressed, round = false, width = boxWidth, height = boxHeight * 0.55f)

        PadControlKind.STICK_LEFT, PadControlKind.STICK_RIGHT -> {
            val offset = visual.stickOffsets[index]
            Stick(
                offset = Offset(offset?.x ?: 0f, offset?.y ?: 0f),
                pressed = false,
                size = boxWidth,
                knobSize = boxWidth * 0.42f,
                contentDescription = PadLabels.of(spec.kind, isPs5),
            )
        }

        // Tombol tambahan / kombinasi: lingkaran dengan teks dari comboLabel (mis. "L1+R1").
        PadControlKind.COMBO ->
            SmallButton(
                label = spec.params.comboLabel.ifBlank { "+" },
                pressed = pressed,
                round = true,
                showLabel = true,
                width = boxWidth,
                height = boxHeight,
            )

        PadControlKind.STEERING ->
            SteeringWheelView(
                skin = ButtonSkins.get(spec.params.skinId),
                angle = visual.steerAngles[index],
                size = minOf(boxWidth, boxHeight),
            )

        PadControlKind.STEER_LEFT ->
            ShoulderButton(label = "\u2190", pressed = pressed, width = boxWidth, height = boxHeight)

        PadControlKind.STEER_RIGHT ->
            ShoulderButton(label = "\u2192", pressed = pressed, width = boxWidth, height = boxHeight)

        PadControlKind.TOUCHPAD -> {
            val points = visual.touchpadPoints[index].orEmpty()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (pressed) colors.padPressed.copy(alpha = 0.35f) else colors.padFill, shapes.panel)
                    .border(shapes.padStrokeWidth, colors.padStroke, shapes.panel),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    for (point in points) {
                        drawCircle(
                            color = colors.primaryBright,
                            radius = size.minDimension * 0.06f,
                            center = Offset(point.u * size.width, point.v * size.height),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Area swipe-to-look. Saat bermain hanya tampil samar sesuai `opacity` (0.0 = tak terlihat, tetap aktif);
 * di Layout Editor selalu ada garis batas tipis dan label SWIPE.
 */
@Composable
private fun SwipeZoneView(spec: PadControlSpec, pressed: Boolean, editorMode: Boolean) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    if (editorMode) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.padFill.copy(alpha = 0.6f * spec.opacity), shapes.panel)
                .border(1.dp, colors.primaryBright.copy(alpha = 0.6f), shapes.panel),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (spec.isMouseZone) "MOUSE" else "SWIPE",
                style = RemotePadTheme.type.label.localized(),
                color = colors.text.copy(alpha = 0.8f),
                maxLines = 1,
                softWrap = false,
            )
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (pressed) colors.padPressed.copy(alpha = 0.35f) else colors.padFill, shapes.panel)
                .border(shapes.padStrokeWidth, colors.padStroke, shapes.panel),
        )
    }
}

/** core-input 的方向 → core-ui 的方向。 */
private fun PadVisual.directionsAt(index: Int): Set<PadDirection> =
    dpadDirections[index].orEmpty().mapTo(HashSet()) {
        when (it) {
            DpadDirection.UP -> PadDirection.UP
            DpadDirection.DOWN -> PadDirection.DOWN
            DpadDirection.LEFT -> PadDirection.LEFT
            DpadDirection.RIGHT -> PadDirection.RIGHT
        }
    }

/**
 * 搖桿／十字鍵切換膠囊（15 §2.5，形狀與描邊照 05 §5.1 的 `small`、§5.2 的手柄按鍵 1dp）。
 *
 * 只負責外觀：命中判定在 [com.dylan.remotepad.core.input.touch.VirtualPadEngine]，
 * 所以編輯器（沒有引擎、`onPointer` 是 null）裡它按不動，拖曳與縮放仍然吃整個控件。
 */
@Composable
private fun TogglePillView(
    mode: StickDpadMode,
    skin: ImageBitmap?,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    if (skin != null) {
        Image(
            bitmap = skin,
            contentDescription = PadLabels.togglePill(mode),
            contentScale = ContentScale.FillBounds,
            modifier = modifier.size(width = width, height = height),
        )
        return
    }
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .background(colors.padFill, shapes.small)
            .border(shapes.padStrokeWidth, colors.padStroke, shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = PadLabels.togglePill(mode),
            style = RemotePadTheme.type.label.localized(),
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            softWrap = false,
        )
    }
}

/** Gambar kustom yang mengisi kotak tombol; mengecil sedikit saat ditekan. */
@Composable
private fun SkinImage(skin: ImageBitmap, description: String, pressed: Boolean) {
    Image(
        bitmap = skin,
        contentDescription = description,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val s = if (pressed) 0.9f else 1f
                scaleX = s
                scaleY = s
                alpha = if (pressed) 0.7f else 1f
            },
    )
}

/**
 * Setir. [angle] null = tidak dipegang: berputar halus kembali lurus. Saat dipegang mengikuti jari
 * tanpa animasi supaya tidak terasa lambat. Gambar kustom ikut berputar.
 */
@Composable
private fun SteeringWheelView(skin: ImageBitmap?, angle: Float?, size: Dp) {
    val colors = RemotePadTheme.colors
    val shown by animateFloatAsState(
        targetValue = angle ?: 0f,
        animationSpec = if (angle != null) {
            snap<Float>()
        } else {
            spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        },
        label = "steerAngle",
    )
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val rotated = Modifier.size(size).graphicsLayer { rotationZ = shown }
        if (skin != null) {
            Image(bitmap = skin, contentDescription = "SETIR", contentScale = ContentScale.Fit, modifier = rotated)
        } else {
            Canvas(modifier = rotated) {
                val radius = this.size.minDimension / 2f
                val rim = radius * 0.18f
                val line = 1.dp.toPx()
                drawCircle(color = colors.padFill, radius = radius - rim / 2f, style = Stroke(rim))
                drawCircle(color = colors.padStickRing, radius = radius - line, style = Stroke(line * 2f))
                drawCircle(color = colors.padStickRing, radius = radius - rim, style = Stroke(line * 2f))
                val inner = radius - rim
                listOf(Offset(-inner, 0f), Offset(inner, 0f), Offset(0f, inner)).forEach { end ->
                    drawLine(colors.padStickKnobStroke, center, center + end, strokeWidth = rim * 0.6f)
                }
                drawCircle(color = colors.padStickKnobFill, radius = radius * 0.24f)
                drawCircle(color = colors.padStickKnobStroke, radius = radius * 0.24f, style = Stroke(line))
                // Penanda posisi jam 12 supaya putarannya terlihat.
                drawCircle(colors.primaryBright, radius = rim * 0.35f, center = center + Offset(0f, -radius + rim / 2f))
            }
        }
    }
}

/** Joystick dengan gambar kustom: dasar dan bulatan boleh diganti sendiri-sendiri. */
@Composable
private fun SkinnedStick(base: ImageBitmap?, knob: ImageBitmap?, offset: Offset, size: Dp) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val knobSize = size * 0.42f
    val travel = (size - knobSize) / 2f
    val magnitude = hypot(offset.x, offset.y)
    val scale = if (magnitude > 1f) 1f / magnitude else 1f
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        if (base != null) {
            Image(
                bitmap = base,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.padFill, CircleShape)
                    .border(shapes.padStrokeWidth, colors.padStickRing, CircleShape),
            )
        }
        val knobModifier = Modifier
            .size(knobSize)
            .offset(x = travel * (offset.x * scale), y = travel * (offset.y * scale))
        if (knob != null) {
            Image(
                bitmap = knob,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = knobModifier,
            )
        } else {
            Box(
                modifier = knobModifier
                    .background(colors.padStickKnobFill, CircleShape)
                    .border(shapes.padStrokeWidth, colors.padStickKnobStroke, CircleShape),
            )
        }
    }
}
