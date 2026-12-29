package com.dylan.remotepad.core.input.layout

import com.dylan.remotepad.core.session.ControllerButton
import kotlinx.serialization.Serializable
import kotlin.math.min

/** 佈局方向；直橫向各自獨立一份（01 §4.2）。 */
@Serializable
enum class PadOrientation { LANDSCAPE, PORTRAIT }

/** Kapan tombol "pindah layout" bekerja. */
@Serializable
enum class SwitchTrigger {
    /** Pindah saat tombol ditekan; layout baru menetap sampai ada tombol pindah lain. */
    PRESS,

    /** Pindah selama tombol ditahan; kembali ke layout sebelumnya saat dilepas. */
    HOLD,
}

/** 搖桿模式。 */
@Serializable
enum class StickMode {
    /** 原點固定在控件中心。 */
    FIXED,

    /** 原點取第一次落點，手指拉出半徑後原點跟著移動。 */
    FOLLOW,

    /**
     * Geser kamera langsung (swipe-to-look), berbasis delta gerak jari.
     *
     * Hanya berlaku untuk [PadControlKind.STICK_RIGHT]; pada kontrol lain nilai ini diperlakukan
     * seperti [FIXED]. Area sentuhnya persegi panjang dan digambar di lapisan paling belakang.
     */
    SWIPE,

    /**
     * Seperti mouse: gerak jari ditabung lalu dikuras menjadi analog kanan, jadi flick cepat
     * tetap berputar sampai tabungannya habis. Hanya untuk STICK_RIGHT; areanya seperti SWIPE.
     */
    MOUSE_LIKE,
}

/**
 * [PadControlKind.STICK_DPAD_TOGGLE] 這一刻是搖桿還是十字鍵（15 §2.5）。
 *
 * 存在 [PadControlParams.toggleMode]，所以切換過的狀態會跟著佈局一起存檔與匯出。
 */
@Serializable
enum class StickDpadMode {
    STICK,
    DPAD,
    ;

    fun toggled(): StickDpadMode = if (this == STICK) DPAD else STICK
}

/** [PadControlKind.STICK_DPAD_TOGGLE] 在搖桿模式時驅動哪一根搖桿。 */
@Serializable
enum class PadStickSide { LEFT, RIGHT }

/** 控件種類。一個 kind 對應一個可繪製、可命中的元件。 */
@Serializable
enum class PadControlKind {
    FACE_CROSS,
    FACE_MOON,
    FACE_BOX,
    FACE_PYRAMID,

    /** 單一十字控件，內部依角度判 8 向。 */
    DPAD,

    L1,
    R1,

    /** 類比扳機，按住即滿值。 */
    L2,

    /** 類比扳機，按住即滿值。 */
    R2,

    L3,
    R3,
    OPTIONS,
    SHARE,
    PS,

    /** 麥克風靜音鍵；協定沒有對應位元，只回報按壓給上層處理。 */
    MIC,

    STICK_LEFT,
    STICK_RIGHT,

    /** 矩形觸控區：單指滑動、雙指、點擊。 */
    TOUCHPAD,

    /**
     * 搖桿／十字鍵合體控件（15 §2.5）：同一個圓裡兩種模式，下緣一顆膠囊點了切換。
     *
     * 模式與驅動哪一根搖桿存在 [PadControlParams.toggleMode] 與 [PadControlParams.toggleSide]。
     * 一個控件而不是兩個疊著隱藏：串流用的 Compact 佈局要把左右兩塊拇指區壓到最小，
     * 兩個控件會把命中框互相擠掉，而使用者要的其實是「這一塊現在是什麼」。
     */
    STICK_DPAD_TOGGLE,

    /** Tombol tambahan / kombinasi: menekan beberapa tombol sekaligus (lihat params.comboMask). */
    COMBO,

    /** Setir virtual: diputar dengan jari, menggerakkan analog kiri sumbu X secara proporsional. */
    STEERING,

    /** Tombol belok kiri: analog kiri penuh ke kiri selama ditekan. */
    STEER_LEFT,

    /** Tombol belok kanan: analog kiri penuh ke kanan selama ditekan. */
    STEER_RIGHT,
    ;

    /** 對應的按鍵位元；沒有直接對應的回 0。 */
    val buttonMask: Int
        get() = when (this) {
            FACE_CROSS -> ControllerButton.CROSS
            FACE_MOON -> ControllerButton.MOON
            FACE_BOX -> ControllerButton.BOX
            FACE_PYRAMID -> ControllerButton.PYRAMID
            L1 -> ControllerButton.L1
            R1 -> ControllerButton.R1
            L3 -> ControllerButton.L3
            R3 -> ControllerButton.R3
            OPTIONS -> ControllerButton.OPTIONS
            SHARE -> ControllerButton.SHARE
            PS -> ControllerButton.PS
            else -> 0
        }

    /** 命中判定用圓形（true）或矩形（false）。 */
    val isRound: Boolean
        get() = when (this) {
            DPAD, L1, R1, L2, R2, TOUCHPAD, STEER_LEFT, STEER_RIGHT -> false
            else -> true
        }

    val isStick: Boolean get() = this == STICK_LEFT || this == STICK_RIGHT

    val isAnalogTrigger: Boolean get() = this == L2 || this == R2

    val isSteerButton: Boolean get() = this == STEER_LEFT || this == STEER_RIGHT

    /** Kontrol mengemudi; bisa ditambah dan dihapus dari editor. */
    val isDriving: Boolean get() = this == STEERING || isSteerButton

    /** Arah analog kiri untuk tombol belok: -1 kiri, 1 kanan, 0 untuk kontrol lain. */
    val steerDirection: Int
        get() = when (this) {
            STEER_LEFT -> -1
            STEER_RIGHT -> 1
            else -> 0
        }

    /** 命中框寬 ÷ size 的預設值（params 沒填時用）。 */
    val defaultWidthRatio: Float get() = 1f

    /** 命中框高 ÷ size 的預設值（05 §6：肩鍵 96 × 34）。 */
    val defaultHeightRatio: Float
        get() = when (this) {
            L1, R1, L2, R2 -> 0.36f
            TOUCHPAD -> 0.5f
            else -> 1f
        }
}

/**
 * 控件的可調參數。全部有預設值，舊檔缺欄位時自動補上。
 *
 * [widthRatio] / [heightRatio] 為 0 代表沿用 [PadControlKind] 的預設比例。
 */
@Serializable
data class PadControlParams(
    /** 搖桿模式。 */
    val stickMode: StickMode = StickMode.FIXED,

    /** 搖桿死區，0..0.5。 */
    val deadZone: Float = 0.15f,

    /** Sensitivitas joystick / swipe, 0.25..5. */
    val sensitivity: Float = 1f,

    /** 命中框寬 ÷ size；0 表示用 kind 預設。 */
    val widthRatio: Float = 0f,

    /** 命中框高 ÷ size；0 表示用 kind 預設。 */
    val heightRatio: Float = 0f,

    /** Id gambar kustom milik tombol di layout ini saja. */
    val skinId: String = "",

    /** 十字鍵中心不觸發的半徑比例，0..0.6。 */
    val centerDeadZone: Float = 0.25f,

    /** 類比扳機是否依按壓位置給壓力值；關閉時按住即滿值。 */
    val pressure: Boolean = false,

    /** 壓力對應開啟時的起始值（控件上緣），0.1..1。 */
    val pressureBase: Float = 0.35f,

    /**
     * [PadControlKind.STICK_DPAD_TOGGLE] 目前的模式（15 §2.5）。
     *
     * 有預設值，所以舊檔沒有這個欄位時自動是搖桿模式；其他 kind 不理會它。
     */
    val toggleMode: StickDpadMode = StickDpadMode.STICK,

    /** [PadControlKind.STICK_DPAD_TOGGLE] 在搖桿模式驅動左或右搖桿。 */
    val toggleSide: PadStickSide = PadStickSide.LEFT,

    /** Khusus COMBO: gabungan bit tombol yang ditekan sekaligus. */
    val comboMask: Int = 0,

    /** Khusus COMBO: teks di tombol, misalnya "L1+R1". */
    val comboLabel: String = "",

    /** Jeda (ms) sebelum tombol susulan COMBO ditekan. */
    val comboStaggerMs: Long = 40L,
    /** Lama minimal (ms) COMBO ditahan saat diketuk. */
    val comboHoldMs: Long = 150L,

    /** Khusus COMBO: id unik untuk menyimpan gambar kustomnya. */
    val comboId: String = "",

    /** Khusus COMBO: ikut menekan pelatuk L2 penuh (255). */
    val comboL2: Boolean = false,

    /** Khusus COMBO: ikut menekan pelatuk R2 penuh (255). */
    val comboR2: Boolean = false,

    /** Tombol biasa: ketuk sekali = tertahan terus, ketuk lagi = lepas. */
    val autoHold: Boolean = false,

    /** Tombol biasa: selama ditekan (atau tertahan), tombol ditekan-lepas sendiri. */
    val turbo: Boolean = false,

    /** Kecepatan turbo: siklus tekan-lepas per detik (1..20). */
    val turboHz: Int = 10,

    /** Id layout tujuan saat tombol ini dipakai; kosong = tidak pindah layout. */
    val switchLayoutId: String = "",

    /** Pindah saat ditekan (menetap) atau selama ditahan (kembali saat dilepas). */
    val switchTrigger: SwitchTrigger = SwitchTrigger.PRESS,

    /** MOUSE_LIKE: dorongan minimum analog untuk melewati deadzone game (0..0.4). */
    val antiDeadZone: Float = 0.12f,

    /** MOUSE_LIKE: tabungan gerak maksimum; 1.0 = satu detik dorongan penuh pada drain speed 1. */
    val mouseQueueMax: Float = 3f,

    /** MOUSE_LIKE: laju menguras tabungan (0.25..3). Lebih besar = putaran lebih cepat selesai. */
    val mouseDrainSpeed: Float = 1f,

    /** STEERING: sudut putar maksimum ke tiap sisi (derajat); di sudut ini analog penuh. */
    val steerMaxAngle: Float = DEFAULT_STEER_ANGLE,
) {
    /** 夾到合法範圍；解析外部 JSON 後一律走一次。 */
    fun sanitized(): PadControlParams = copy(
        comboStaggerMs = comboStaggerMs.coerceIn(0L, 1000L),
        comboHoldMs = comboHoldMs.coerceIn(0L, 3000L),
        deadZone = deadZone.coerceIn(0f, 0.9f),
        sensitivity = sensitivity.coerceIn(0.25f, 20f),
        widthRatio = widthRatio.coerceIn(0f, 8f),
        heightRatio = heightRatio.coerceIn(0f, 8f),
        centerDeadZone = centerDeadZone.coerceIn(0f, 0.6f),
        pressureBase = pressureBase.coerceIn(0.1f, 1f),
        turboHz = turboHz.coerceIn(1, 20),
        antiDeadZone = antiDeadZone.coerceIn(0f, 0.4f),
        mouseQueueMax = mouseQueueMax.coerceIn(0.5f, 8f),
        mouseDrainSpeed = mouseDrainSpeed.coerceIn(0.25f, 3f),
        steerMaxAngle = steerMaxAngle.coerceIn(MIN_STEER_ANGLE, MAX_STEER_ANGLE),
    )

    companion object {
        const val MIN_STEER_ANGLE: Float = 45f
        const val MAX_STEER_ANGLE: Float = 450f
        const val DEFAULT_STEER_ANGLE: Float = 135f
    }
}

/**
 * 一個控件的規格。
 *
 * 座標與尺寸都是比例：[centerX] 對畫布寬、[centerY] 對畫布高、[size] 對短邊，
 * 這樣同一套算法可以直接套到橫向與直向，而兩個方向又各自存一份佈局。
 */
@Serializable
data class PadControlSpec(
    val kind: PadControlKind,
    val centerX: Float,
    val centerY: Float,
    val size: Float,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val params: PadControlParams = PadControlParams(),
) {
    /** STICK_RIGHT dengan SWIPE atau MOUSE_LIKE: area geser kamera, bukan joystick bulat. */
    val isSwipeZone: Boolean
        get() = kind == PadControlKind.STICK_RIGHT &&
            (params.stickMode == StickMode.SWIPE || params.stickMode == StickMode.MOUSE_LIKE)

    /** Area geser dengan mode [StickMode.MOUSE_LIKE]. */
    val isMouseZone: Boolean
        get() = kind == PadControlKind.STICK_RIGHT && params.stickMode == StickMode.MOUSE_LIKE

    /** Opasitas minimum; area SWIPE boleh 0.0 (tak terlihat tapi tetap menerima sentuhan). */
    val minOpacity: Float get() = if (isSwipeZone) 0f else MIN_OPACITY

    fun sanitized(): PadControlSpec = copy(
        centerX = centerX.coerceIn(0f, 1f),
        centerY = centerY.coerceIn(0f, 1f),
        size = size.coerceIn(MIN_SIZE, MAX_SIZE),
        opacity = opacity.coerceIn(minOpacity, 1f),
        params = params.sanitized(),
    )

    companion object {
        const val MIN_SIZE: Float = 0.02f
        const val MAX_SIZE: Float = 1f
        const val MIN_OPACITY: Float = 0.05f
    }
}

/**
 * Ukuran bawaan area [StickMode.SWIPE] bila `widthRatio` / `heightRatio` bernilai 0.
 *
 * Rasio dikali `size` × sisi pendek layar: dengan `size = 0.5` di layar landscape 16:9
 * area kira-kira menutup separuh kanan layar (lebar ≈ 0.9 × sisi pendek, tinggi ≈ 1.0 × sisi pendek
 * pada 1.8 / 2.0).
 */
object SwipeZone {
    const val DEFAULT_WIDTH_RATIO: Float = 1.8f
    const val DEFAULT_HEIGHT_RATIO: Float = 2.0f
}

/** 一套佈局。[version] 不符時 [PadLayoutJson.decode] 會失敗。 */
@Serializable
data class PadLayout(
    val id: String,
    val name: String,
    val orientation: PadOrientation,
    val controls: List<PadControlSpec>,
    val version: Int = CURRENT_VERSION,
) {
    fun sanitized(): PadLayout = copy(controls = controls.map(PadControlSpec::sanitized))

    /** 只留看得見的控件；命中判定用。 */
    val activeControls: List<PadControlSpec> get() = controls.filter { it.visible }

    companion object {
        const val CURRENT_VERSION: Int = 1
    }
}

/** 控件在畫布上的實際盒子（像素）。 */
data class PadControlBox(
    val centerX: Float,
    val centerY: Float,
    val halfWidth: Float,
    val halfHeight: Float,
) {
    val left: Float get() = centerX - halfWidth
    val top: Float get() = centerY - halfHeight
    val right: Float get() = centerX + halfWidth
    val bottom: Float get() = centerY + halfHeight
    val width: Float get() = halfWidth * 2f
    val height: Float get() = halfHeight * 2f

    /** 圓形近似用的內切半徑。 */
    val inscribedRadius: Float get() = min(halfWidth, halfHeight)
}

/** 把比例換算成畫布上的像素盒子。 */
fun PadControlSpec.boxIn(width: Float, height: Float): PadControlBox {
    val shortSide = min(width, height)
    val swipe = isSwipeZone
    val wr = when {
        params.widthRatio > 0f -> params.widthRatio
        swipe -> SwipeZone.DEFAULT_WIDTH_RATIO
        else -> kind.defaultWidthRatio
    }
    val hr = when {
        params.heightRatio > 0f -> params.heightRatio
        swipe -> SwipeZone.DEFAULT_HEIGHT_RATIO
        else -> kind.defaultHeightRatio
    }
    return PadControlBox(
        centerX = centerX * width,
        centerY = centerY * height,
        halfWidth = size * shortSide * wr / 2f,
        halfHeight = size * shortSide * hr / 2f,
    )
}

/**
 * 搖桿／十字鍵切換膠囊的幾何（15 §2.5）。
 *
 * 膠囊畫在控件盒子**內側**的下緣，不另外撐大命中框：撐大的話 Compact 佈局裡
 * 搖桿下方那一圈會吃掉面鍵與底部功能鍵的空間，而編輯器的拖曳邊界也會跟著不準。
 */
object TogglePill {
    /** 膠囊寬 ÷ 控件盒寬。 */
    const val WIDTH_RATIO: Float = 0.58f

    /** 膠囊高 ÷ 控件盒高。 */
    const val HEIGHT_RATIO: Float = 0.20f

    /** 膠囊底邊離控件盒底邊的距離 ÷ 控件盒高。 */
    const val BOTTOM_INSET_RATIO: Float = 0.03f
}

/** 切換膠囊在畫布上的盒子；不是合體控件時回 null。 */
fun PadControlSpec.togglePillIn(width: Float, height: Float): PadControlBox? {
    if (kind != PadControlKind.STICK_DPAD_TOGGLE) return null
    val box = boxIn(width, height)
    if (box.halfWidth <= 0f || box.halfHeight <= 0f) return null
    val halfW = box.halfWidth * TogglePill.WIDTH_RATIO
    val halfH = box.halfHeight * TogglePill.HEIGHT_RATIO
    val bottom = box.bottom - box.height * TogglePill.BOTTOM_INSET_RATIO
    return PadControlBox(
        centerX = box.centerX,
        centerY = bottom - halfH,
        halfWidth = halfW,
        halfHeight = halfH,
    )
}

/** 這個點是不是落在切換膠囊上（引擎用來把落點判成「切模式」而不是「推搖桿」）。 */
fun PadControlSpec.togglePillContains(x: Float, y: Float, width: Float, height: Float): Boolean {
    val pill = togglePillIn(width, height) ?: return false
    return x in pill.left..pill.right && y in pill.top..pill.bottom
}

/** 命中判定：圓形控件用橢圓、其餘用矩形。 */
fun PadControlSpec.containsPoint(x: Float, y: Float, width: Float, height: Float): Boolean {
    val box = boxIn(width, height)
    if (box.halfWidth <= 0f || box.halfHeight <= 0f) return false
    val dx = (x - box.centerX) / box.halfWidth
    val dy = (y - box.centerY) / box.halfHeight
    // Area SWIPE selalu persegi panjang: elips akan membuang sudut-sudut area yang lebar.
    val round = kind.isRound && !isSwipeZone
    return if (round) dx * dx + dy * dy <= 1f else dx in -1f..1f && dy in -1f..1f
}

/** Bit tombol yang dikirim saat kontrol ini ditekan; COMBO memakai comboMask. */
val PadControlSpec.effectiveMask: Int
    get() = if (kind == PadControlKind.COMBO) params.comboMask else kind.buttonMask

/** Kunci penyimpanan gambar kustom: satu per jenis tombol, atau satu per tombol COMBO. */
val PadControlSpec.skinKey: String
    get() = if (kind == PadControlKind.COMBO) "COMBO_" + params.comboId else kind.name

/** Satu dari 4 tombol arah hasil pemisahan D-pad. Id tetap supaya gambar kustomnya sama di semua layout. */
private class DpadPart(val id: String, val label: String, val mask: Int, val dx: Float, val dy: Float)

private val dpadParts: List<DpadPart> = listOf(
    DpadPart("dpad_up", "\u2191", ControllerButton.DPAD_UP, 0f, -1f),
    DpadPart("dpad_down", "\u2193", ControllerButton.DPAD_DOWN, 0f, 1f),
    DpadPart("dpad_left", "\u2190", ControllerButton.DPAD_LEFT, -1f, 0f),
    DpadPart("dpad_right", "\u2192", ControllerButton.DPAD_RIGHT, 1f, 0f),
)

/** Jarak pusat tombol arah dari pusat D-pad (x sisi D-pad). */
private const val SEPARATED_DPAD_OFFSET: Float = 0.34f

/** Diameter tombol arah (x sisi D-pad). */
private const val SEPARATED_DPAD_BUTTON: Float = 0.32f

/**
 * Memecah satu kontrol DPAD (palang) menjadi 4 tombol bulat yang berdiri sendiri
 * (atas, bawah, kiri, kanan). Kontrol selain DPAD dikembalikan apa adanya.
 *
 * [canvasWidth] dan [canvasHeight] dalam piksel dipakai untuk mengubah jarak piksel ke rasio layar.
 */
fun PadControlSpec.separatedDpad(canvasWidth: Float, canvasHeight: Float): List<PadControlSpec> {
    if (kind != PadControlKind.DPAD) return listOf(this)
    val w = if (canvasWidth > 0f) canvasWidth else 1920f
    val h = if (canvasHeight > 0f) canvasHeight else 1080f
    val offsetPx = SEPARATED_DPAD_OFFSET * size * min(w, h)
    return dpadParts.map { part ->
        PadControlSpec(
            kind = PadControlKind.COMBO,
            centerX = centerX + part.dx * offsetPx / w,
            centerY = centerY + part.dy * offsetPx / h,
            size = (size * SEPARATED_DPAD_BUTTON).coerceAtLeast(PadControlSpec.MIN_SIZE),
            opacity = opacity,
            visible = visible,
            params = PadControlParams(comboMask = part.mask, comboLabel = part.label, comboId = part.id),
        )
    }
}

/** Seluruh D-pad di layout ini dipecah jadi 4 tombol terpisah (dipakai untuk layout bawaan). */
fun PadLayout.withSeparatedDpad(): PadLayout {
    val portrait = orientation == PadOrientation.PORTRAIT
    val w = if (portrait) 1080f else 1920f
    val h = if (portrait) 1920f else 1080f
    return copy(controls = controls.flatMap { it.separatedDpad(w, h) })
}

/**
 * Semua tombol boleh memindah layout. Joystick dan area SWIPE tidak, karena setiap geseran
 * akan memindah layout (pakai L3 / R3 untuk klik stik).
 */
val PadControlKind.supportsLayoutSwitch: Boolean
    get() = !isStick && this != PadControlKind.STEERING

/** Jenis tombol yang boleh punya tahan-otomatis dan tekan-otomatis (turbo). */
val PadControlKind.supportsAutoActions: Boolean
    get() = when (this) {
        PadControlKind.FACE_CROSS,
        PadControlKind.FACE_MOON,
        PadControlKind.FACE_BOX,
        PadControlKind.FACE_PYRAMID,
        PadControlKind.L1,
        PadControlKind.R1,
        PadControlKind.L2,
        PadControlKind.R2,
        PadControlKind.L3,
        PadControlKind.R3,
        PadControlKind.OPTIONS,
        PadControlKind.SHARE,
        PadControlKind.PS,
        PadControlKind.COMBO,
        PadControlKind.STEER_LEFT,
        PadControlKind.STEER_RIGHT,
        -> true

        else -> false
    }
