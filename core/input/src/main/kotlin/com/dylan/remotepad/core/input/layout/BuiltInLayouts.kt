package com.dylan.remotepad.core.input.layout

/**
 * 五套內建佈局（01 §4.2、15 §2.5）：標準、串流精簡、單手遙控、格鬥、賽車。
 *
 * 橫向五套齊全，直向提供標準、串流精簡與遙控三套；其餘方向由編輯器複製後另存。
 * [PadLayout.name] 是英文預設名，UI 應該用 [id] 對到自己的字串資源顯示。
 */
object BuiltInLayouts {

    const val STANDARD_LANDSCAPE: String = "builtin.standard.landscape"
    const val STANDARD_PORTRAIT: String = "builtin.standard.portrait"
    const val REMOTE_LANDSCAPE: String = "builtin.remote.landscape"
    const val REMOTE_PORTRAIT: String = "builtin.remote.portrait"
    const val FIGHTING_LANDSCAPE: String = "builtin.fighting.landscape"
    const val RACING_LANDSCAPE: String = "builtin.racing.landscape"

    /** 串流專用精簡佈局（15 §2.5）：小、淡、集中在兩側拇指能到的地方。 */
    const val STREAM_COMPACT_LANDSCAPE: String = "builtin.streamcompact.landscape"
    const val STREAM_COMPACT_PORTRAIT: String = "builtin.streamcompact.portrait"

    /**
     * 內建佈局的內容版本。改了任何座標或控件就把這個數字加一。
     *
     * 種子只在資料庫空的時候寫入，所以沒有這個版本通道的話，改座標對既有安裝完全無效
     * （實機回饋 一-3）。啟動時由 PadLayoutSeeder 比對，舊的就重寫內建那幾列。
     */
    const val BUILT_IN_VERSION: Int = 5

    /** 全部內建佈局，順序即預設排序。 */
    val all: List<PadLayout> by lazy {
        listOf(
            standardLandscape(),
            standardPortrait(),
            streamCompactLandscape(),
            streamCompactPortrait(),
            remoteLandscape(),
            remotePortrait(),
            fightingLandscape(),
            racingLandscape(),
        )
    }

    fun byId(id: String): PadLayout? = all.firstOrNull { it.id == id }

    fun defaultFor(orientation: PadOrientation): PadLayout =
        if (orientation == PadOrientation.PORTRAIT) standardPortrait() else standardLandscape()

    /** 串流頁的預設佈局（15 §2.5）；控制器模式仍然用 [defaultFor]。 */
    fun streamDefaultFor(orientation: PadOrientation): PadLayout =
        if (orientation == PadOrientation.PORTRAIT) streamCompactPortrait() else streamCompactLandscape()

    /** 串流預設佈局的 id，不必建整套物件就能比對。 */
    fun streamDefaultIdFor(orientation: PadOrientation): String =
        if (orientation == PadOrientation.PORTRAIT) STREAM_COMPACT_PORTRAIT else STREAM_COMPACT_LANDSCAPE

    // -----------------------------------------------------------------------
    // 標準
    // -----------------------------------------------------------------------

    /** 完整佈局：雙搖桿、十字鍵、四面鍵、肩鍵扳機、L3／R3、功能鍵、觸控板。 */
    fun standardLandscape(): PadLayout = PadLayout(
        id = STANDARD_LANDSCAPE,
        name = "Standard",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            // 全部往畫面中央收：頂部要留給 HUD（連線狀態／佈局／按住退出）與外圈框線，
            // 貼著上緣與左右緣會與它們打架。肩鍵的上緣要落在 HUD 帶狀區（約 0.14 高）之下。
            shoulder(PadControlKind.L2, 0.12f, 0.20f, 0.20f),
            shoulder(PadControlKind.L1, 0.12f, 0.32f, 0.20f),
            shoulder(PadControlKind.R2, 0.88f, 0.20f, 0.20f),
            shoulder(PadControlKind.R1, 0.88f, 0.32f, 0.20f),
            dpad(0.13f, 0.62f, 0.30f),
            // L3／R3 是「壓下搖桿」，貼在搖桿正上方才對得上直覺；原本擺在畫面中段
            // （y = 0.30）既不在搖桿上、又是拇指容易誤觸的區域（實機回饋 一-3）
            round(PadControlKind.L3, 0.32f, 0.48f, 0.09f),
            round(PadControlKind.R3, 0.68f, 0.48f, 0.09f),
            stick(PadControlKind.STICK_LEFT, 0.32f, 0.72f, 0.34f),
            stick(PadControlKind.STICK_RIGHT, 0.68f, 0.72f, 0.34f),
            round(PadControlKind.FACE_PYRAMID, 0.87f, 0.48f, 0.12f),
            round(PadControlKind.FACE_BOX, 0.805f, 0.60f, 0.12f),
            round(PadControlKind.FACE_MOON, 0.935f, 0.60f, 0.12f),
            round(PadControlKind.FACE_CROSS, 0.87f, 0.72f, 0.12f),
            round(PadControlKind.SHARE, 0.40f, 0.20f, 0.09f),
            round(PadControlKind.MIC, 0.50f, 0.20f, 0.09f),
            round(PadControlKind.OPTIONS, 0.60f, 0.20f, 0.09f),
            touchpad(0.50f, 0.42f, 0.26f),
            round(PadControlKind.PS, 0.50f, 0.90f, 0.09f),
        ),
    ).withSeparatedDpad()

    /** 直向標準：控件集中在下半部，上半部留給串流畫面。 */
    fun standardPortrait(): PadLayout = PadLayout(
        id = STANDARD_PORTRAIT,
        name = "Standard",
        orientation = PadOrientation.PORTRAIT,
        controls = listOf(
            shoulder(PadControlKind.L2, 0.17f, 0.42f, 0.30f),
            shoulder(PadControlKind.L1, 0.17f, 0.485f, 0.30f),
            shoulder(PadControlKind.R2, 0.83f, 0.42f, 0.30f),
            shoulder(PadControlKind.R1, 0.83f, 0.485f, 0.30f),
            dpad(0.18f, 0.66f, 0.28f),
            round(PadControlKind.L3, 0.30f, 0.74f, 0.09f),
            round(PadControlKind.R3, 0.70f, 0.74f, 0.09f),
            stick(PadControlKind.STICK_LEFT, 0.27f, 0.86f, 0.30f),
            stick(PadControlKind.STICK_RIGHT, 0.73f, 0.86f, 0.30f),
            round(PadControlKind.FACE_PYRAMID, 0.81f, 0.5953f, 0.13f),
            round(PadControlKind.FACE_BOX, 0.695f, 0.66f, 0.13f),
            round(PadControlKind.FACE_MOON, 0.925f, 0.66f, 0.13f),
            round(PadControlKind.FACE_CROSS, 0.81f, 0.7247f, 0.13f),
            round(PadControlKind.SHARE, 0.38f, 0.275f, 0.09f),
            round(PadControlKind.MIC, 0.50f, 0.275f, 0.09f),
            round(PadControlKind.OPTIONS, 0.62f, 0.275f, 0.09f),
            touchpad(0.50f, 0.36f, 0.38f),
            round(PadControlKind.PS, 0.50f, 0.945f, 0.09f),
        ),
    ).withSeparatedDpad()

    // -----------------------------------------------------------------------
    // 串流精簡（15 §2.5）：串流頁的預設。所有控件是標準佈局對應控件的 0.7 倍、
    // 透明度 0.35，畫面優先；左右各一個搖桿／十字鍵合體控件，肩鍵貼在它的上緣外側
    // 成弧形，面鍵沿右側合體控件的外緣排成小圓，功能鍵縮成底部一排。
    //
    // 座標不是照著標準佈局等比縮就好：標準佈局是「整片畫布都歸手柄」的排法，直接縮小
    // 只會得到一組擠在中央、兩邊拇指構不到的小鍵。這裡改成兩個拇指扇形，中間整片留給畫面。
    // -----------------------------------------------------------------------

    /** 串流橫向精簡佈局。 */
    fun streamCompactLandscape(): PadLayout = PadLayout(
        id = STREAM_COMPACT_LANDSCAPE,
        name = "Compact",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            // 肩鍵：以合體控件為圓心的弧線（外側偏下 → 上方），沿用矩形命中框，只換位置
            shoulderCompact(PadControlKind.L2, 0.145f, 0.485f, SHOULDER_L),
            shoulderCompact(PadControlKind.L1, 0.088f, 0.600f, SHOULDER_L),
            shoulderCompact(PadControlKind.R2, 0.855f, 0.485f, SHOULDER_L),
            shoulderCompact(PadControlKind.R1, 0.912f, 0.600f, SHOULDER_L),
            // Joystick kiri dan kanan berdiri sendiri; D-pad dipecah jadi 4 tombol terpisah
            compactStick(PadControlKind.STICK_LEFT, 0.20f, 0.70f, TOGGLE_L),
            compactStick(PadControlKind.STICK_RIGHT, 0.80f, 0.70f, TOGGLE_L),
            compactDpad(0.15f, 0.29f, DPAD_L),
            // 面鍵：沿右側合體控件的外緣順時針排（△ 在上、□ 在下），與實體手柄的相對順序一致
            compactRound(PadControlKind.FACE_PYRAMID, 0.8985f, 0.735f, FACE_L),
            compactRound(PadControlKind.FACE_MOON, 0.8705f, 0.841f, FACE_L),
            compactRound(PadControlKind.FACE_CROSS, 0.8175f, 0.897f, FACE_L),
            compactRound(PadControlKind.FACE_BOX, 0.7575f, 0.881f, FACE_L),
            compactRound(PadControlKind.L3, 0.28f, 0.62f, SMALL_L),
            compactRound(PadControlKind.R3, 0.72f, 0.62f, SMALL_L),
            compactTouchpad(0.50f, 0.42f),
            compactRound(PadControlKind.SHARE, 0.44f, 0.92f, SMALL_L),
            compactRound(PadControlKind.MIC, 0.48f, 0.92f, SMALL_L),
            compactRound(PadControlKind.PS, 0.52f, 0.92f, SMALL_L),
            compactRound(PadControlKind.OPTIONS, 0.56f, 0.92f, SMALL_L),
        ),
    ).withSeparatedDpad()

    /** 串流直向精簡佈局：與橫向同一套結構，照直向標準的比例往下收。 */
    fun streamCompactPortrait(): PadLayout = PadLayout(
        id = STREAM_COMPACT_PORTRAIT,
        name = "Compact",
        orientation = PadOrientation.PORTRAIT,
        controls = listOf(
            shoulderCompact(PadControlKind.L2, 0.22f, 0.645f, SHOULDER_P),
            shoulderCompact(PadControlKind.L1, 0.13f, 0.720f, SHOULDER_P),
            shoulderCompact(PadControlKind.R2, 0.78f, 0.645f, SHOULDER_P),
            shoulderCompact(PadControlKind.R1, 0.87f, 0.720f, SHOULDER_P),
            compactStick(PadControlKind.STICK_LEFT, 0.25f, 0.83f, TOGGLE_P),
            compactStick(PadControlKind.STICK_RIGHT, 0.75f, 0.83f, TOGGLE_P),
            compactDpad(0.16f, 0.53f, DPAD_P),
            compactRound(PadControlKind.FACE_PYRAMID, 0.922f, 0.845f, FACE_P),
            compactRound(PadControlKind.FACE_MOON, 0.874f, 0.892f, FACE_P),
            compactRound(PadControlKind.FACE_CROSS, 0.780f, 0.916f, FACE_P),
            compactRound(PadControlKind.FACE_BOX, 0.676f, 0.9095f, FACE_P),
            compactRound(PadControlKind.L3, 0.36f, 0.78f, SMALL_P),
            compactRound(PadControlKind.R3, 0.64f, 0.78f, SMALL_P),
            compactTouchpad(0.50f, 0.62f),
            compactRound(PadControlKind.SHARE, 0.38f, 0.955f, SMALL_P),
            compactRound(PadControlKind.MIC, 0.46f, 0.955f, SMALL_P),
            compactRound(PadControlKind.PS, 0.54f, 0.955f, SMALL_P),
            compactRound(PadControlKind.OPTIONS, 0.62f, 0.955f, SMALL_P),
        ),
    ).withSeparatedDpad()

    // -----------------------------------------------------------------------
    // 單手遙控：大按鍵、只留媒體操作（方向、確認、返回、播放暫停、主鍵長按）
    // -----------------------------------------------------------------------

    fun remoteLandscape(): PadLayout = PadLayout(
        id = REMOTE_LANDSCAPE,
        name = "Remote",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            dpad(0.24f, 0.55f, 0.60f, opacity = 0.9f),
            round(PadControlKind.FACE_CROSS, 0.68f, 0.42f, 0.24f, opacity = 0.9f),
            round(PadControlKind.FACE_MOON, 0.68f, 0.72f, 0.24f, opacity = 0.9f),
            round(PadControlKind.OPTIONS, 0.87f, 0.42f, 0.22f, opacity = 0.9f),
            round(PadControlKind.PS, 0.87f, 0.72f, 0.22f, opacity = 0.9f),
            round(PadControlKind.SHARE, 0.50f, 0.12f, 0.14f, opacity = 0.9f),
        ),
    ).withSeparatedDpad()

    fun remotePortrait(): PadLayout = PadLayout(
        id = REMOTE_PORTRAIT,
        name = "Remote",
        orientation = PadOrientation.PORTRAIT,
        controls = listOf(
            dpad(0.32f, 0.52f, 0.55f, opacity = 0.9f),
            round(PadControlKind.FACE_CROSS, 0.80f, 0.44f, 0.22f, opacity = 0.9f),
            round(PadControlKind.FACE_MOON, 0.80f, 0.60f, 0.22f, opacity = 0.9f),
            round(PadControlKind.OPTIONS, 0.30f, 0.80f, 0.22f, opacity = 0.9f),
            round(PadControlKind.PS, 0.70f, 0.80f, 0.22f, opacity = 0.9f),
            round(PadControlKind.SHARE, 0.50f, 0.22f, 0.16f, opacity = 0.9f),
        ),
    ).withSeparatedDpad()

    // -----------------------------------------------------------------------
    // 格鬥：左邊大十字鍵，右邊 2 × 4 攻擊鍵矩陣
    // -----------------------------------------------------------------------

    fun fightingLandscape(): PadLayout = PadLayout(
        id = FIGHTING_LANDSCAPE,
        name = "Fighting",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            dpad(0.14f, 0.60f, 0.38f),
            stick(PadControlKind.STICK_LEFT, 0.36f, 0.82f, 0.24f),
            round(PadControlKind.FACE_BOX, 0.55f, 0.38f, 0.16f),
            round(PadControlKind.FACE_PYRAMID, 0.65f, 0.38f, 0.16f),
            square(PadControlKind.R1, 0.75f, 0.38f, 0.16f),
            square(PadControlKind.L1, 0.85f, 0.38f, 0.16f),
            round(PadControlKind.FACE_CROSS, 0.55f, 0.62f, 0.16f),
            round(PadControlKind.FACE_MOON, 0.65f, 0.62f, 0.16f),
            square(PadControlKind.R2, 0.75f, 0.62f, 0.16f),
            square(PadControlKind.L2, 0.85f, 0.62f, 0.16f),
            round(PadControlKind.L3, 0.32f, 0.65f, 0.09f),
            round(PadControlKind.R3, 0.40f, 0.65f, 0.09f),
            round(PadControlKind.SHARE, 0.44f, 0.10f, 0.09f),
            round(PadControlKind.PS, 0.52f, 0.10f, 0.09f),
            round(PadControlKind.OPTIONS, 0.60f, 0.10f, 0.09f),
            round(PadControlKind.MIC, 0.68f, 0.10f, 0.09f),
            touchpad(0.62f, 0.88f, 0.18f),
        ),
    ).withSeparatedDpad()

    // -----------------------------------------------------------------------
    // 賽車：左下煞車、右下油門，轉向用跟隨式左搖桿
    // -----------------------------------------------------------------------

    fun racingLandscape(): PadLayout = PadLayout(
        id = RACING_LANDSCAPE,
        name = "Racing",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            pedal(PadControlKind.L2, 0.10f, 0.76f, 0.34f),
            pedal(PadControlKind.R2, 0.90f, 0.76f, 0.34f),
            shoulder(PadControlKind.L1, 0.10f, 0.50f, 0.30f),
            shoulder(PadControlKind.R1, 0.90f, 0.50f, 0.30f),
            dpad(0.10f, 0.22f, 0.24f),
            stick(PadControlKind.STICK_LEFT, 0.30f, 0.55f, 0.28f, mode = StickMode.FOLLOW),
            round(PadControlKind.L3, 0.30f, 0.365f, 0.09f),
            round(PadControlKind.R3, 0.38f, 0.365f, 0.09f),
            round(PadControlKind.FACE_PYRAMID, 0.895f, 0.12f, 0.12f),
            round(PadControlKind.FACE_BOX, 0.8275f, 0.24f, 0.12f),
            round(PadControlKind.FACE_MOON, 0.9625f, 0.24f, 0.12f),
            round(PadControlKind.FACE_CROSS, 0.895f, 0.36f, 0.12f),
            round(PadControlKind.SHARE, 0.46f, 0.10f, 0.09f),
            round(PadControlKind.MIC, 0.54f, 0.10f, 0.09f),
            round(PadControlKind.OPTIONS, 0.62f, 0.10f, 0.09f),
            touchpad(0.68f, 0.62f, 0.24f),
            round(PadControlKind.PS, 0.54f, 0.90f, 0.09f),
        ),
    ).withSeparatedDpad()

    // -----------------------------------------------------------------------
    // 建構輔助
    // -----------------------------------------------------------------------

    private fun round(kind: PadControlKind, x: Float, y: Float, size: Float, opacity: Float = 1f) =
        PadControlSpec(kind = kind, centerX = x, centerY = y, size = size, opacity = opacity)

    private fun dpad(x: Float, y: Float, size: Float, opacity: Float = 1f) =
        PadControlSpec(kind = PadControlKind.DPAD, centerX = x, centerY = y, size = size, opacity = opacity)

    /** 肩鍵：寬扁比例沿用 05 §6 的 96 × 34。 */
    private fun shoulder(kind: PadControlKind, x: Float, y: Float, size: Float) =
        PadControlSpec(kind = kind, centerX = x, centerY = y, size = size)

    /** 方形鍵：格鬥佈局的肩鍵與扳機和面鍵同尺寸。 */
    private fun square(kind: PadControlKind, x: Float, y: Float, size: Float) = PadControlSpec(
        kind = kind,
        centerX = x,
        centerY = y,
        size = size,
        params = PadControlParams(widthRatio = 1f, heightRatio = 1f),
    )

    /** 踏板：加高的扳機，開啟壓力對應。 */
    private fun pedal(kind: PadControlKind, x: Float, y: Float, size: Float) = PadControlSpec(
        kind = kind,
        centerX = x,
        centerY = y,
        size = size,
        params = PadControlParams(widthRatio = 1f, heightRatio = 0.85f, pressure = true),
    )

    private fun stick(
        kind: PadControlKind,
        x: Float,
        y: Float,
        size: Float,
        mode: StickMode = StickMode.FIXED,
    ) = PadControlSpec(
        kind = kind,
        centerX = x,
        centerY = y,
        size = size,
        params = PadControlParams(stickMode = mode),
    )

    private fun touchpad(x: Float, y: Float, size: Float) = PadControlSpec(
        kind = PadControlKind.TOUCHPAD,
        centerX = x,
        centerY = y,
        size = size,
        params = PadControlParams(widthRatio = 1f, heightRatio = 0.5f),
    )

    // ---- 串流精簡佈局專用（15 §2.5） ----

    /**
     * 精簡佈局的透明度。
     *
     * 0.35 是「看得到但不搶畫面」的位置；串流頁的透明度 slider 仍然疊在它之上，
     * 想要更實的人不必改佈局。
     */
    private const val COMPACT_OPACITY: Float = 0.35f

    /** 尺寸全部是標準佈局對應控件的 0.7 倍（觸控板依 15 §2.5 直接定 0.18）。 */
    private const val TOGGLE_L: Float = 0.34f * 0.7f
    private const val SHOULDER_L: Float = 0.20f * 0.7f
    private const val FACE_L: Float = 0.12f * 0.7f
    private const val SMALL_L: Float = 0.09f * 0.7f
    private const val TOGGLE_P: Float = 0.30f * 0.7f
    private const val SHOULDER_P: Float = 0.30f * 0.7f
    private const val FACE_P: Float = 0.13f * 0.7f
    private const val SMALL_P: Float = 0.09f * 0.7f
    private const val COMPACT_TOUCHPAD: Float = 0.18f
    private const val DPAD_L: Float = 0.26f
    private const val DPAD_P: Float = 0.26f

    private fun compactRound(kind: PadControlKind, x: Float, y: Float, size: Float) =
        PadControlSpec(kind = kind, centerX = x, centerY = y, size = size, opacity = COMPACT_OPACITY)

    /** 精簡肩鍵：命中框仍是 05 §6 的 96 × 34 矩形，只換擺放位置（15 §2.5）。 */
    private fun shoulderCompact(kind: PadControlKind, x: Float, y: Float, size: Float) =
        PadControlSpec(kind = kind, centerX = x, centerY = y, size = size, opacity = COMPACT_OPACITY)

    private fun compactStick(kind: PadControlKind, x: Float, y: Float, size: Float) = PadControlSpec(
        kind = kind,
        centerX = x,
        centerY = y,
        size = size,
        opacity = COMPACT_OPACITY,
        params = PadControlParams(stickMode = StickMode.FIXED),
    )

    /** D-pad versi ringkas; otomatis dipecah jadi 4 tombol oleh withSeparatedDpad(). */
    private fun compactDpad(x: Float, y: Float, size: Float) =
        PadControlSpec(kind = PadControlKind.DPAD, centerX = x, centerY = y, size = size, opacity = COMPACT_OPACITY)

    private fun toggle(side: PadStickSide, x: Float, y: Float, size: Float) = PadControlSpec(
        kind = PadControlKind.STICK_DPAD_TOGGLE,
        centerX = x,
        centerY = y,
        size = size,
        opacity = COMPACT_OPACITY,
        params = PadControlParams(toggleMode = StickDpadMode.STICK, toggleSide = side),
    )

    private fun compactTouchpad(x: Float, y: Float) = PadControlSpec(
        kind = PadControlKind.TOUCHPAD,
        centerX = x,
        centerY = y,
        size = COMPACT_TOUCHPAD,
        opacity = COMPACT_OPACITY,
        params = PadControlParams(widthRatio = 1f, heightRatio = 0.5f),
    )
}
