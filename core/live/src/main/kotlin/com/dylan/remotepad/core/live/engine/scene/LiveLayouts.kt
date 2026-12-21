package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.engine.LayoutTemplate

/**
 * 版面模板的代號與目錄（docs/28 §5.1）。`LiveSettings.layoutId` 存的就是這裡的字串，
 * 存檔後不能改名。
 *
 * `LiveSettings` 只有一個 layoutId，但雙格式時兩張畫布方向不同（docs/28 §5.3），所以
 * [resolve] 負責把另一個方向的代號換成對應的版面，不讓第二張畫布掉到空白。
 */
object LiveLayouts {

    // 橫式
    /** 遊戲鋪滿。 */
    const val FULL = "full"

    /** 遊戲鋪滿＋鏡頭小窗（位置用 `CameraSettings.rectLandscape`）。 */
    const val PIP = "pip"

    /** 遊戲靠左約 78%，右側一欄上鏡頭、下聊天室。 */
    const val SIDE = "side"

    // 直式
    /** 遊戲 16:9 等比放在上方，下方鏡頭與聊天室，底是遊戲畫面的模糊放大。 */
    const val STACK = "stack"

    /** 遊戲置中、上下模糊鋪底，鏡頭小窗疊在下方。 */
    const val CENTER = "center"

    /** 遊戲裁滿直式畫布，鏡頭小窗。 */
    const val FULLCROP = "fullcrop"

    /**
     * needsOverlays 的判法：版面本身「少了鏡頭或側欄就不成立」才算。
     * - `pip` 沒有鏡頭就等於 `full`，`side`／`stack` 的格子是為鏡頭與聊天室留的 → true
     * - `center` 的重點是模糊鋪底、`fullcrop` 的重點是裁滿，鏡頭只是可選的小窗 → false
     *   （沒有 LIVE_OVERLAYS 時引擎會把鏡頭關掉，這兩個版面照樣好看）
     *
     * 直式版面本身還要 LIVE_VERTICAL，那一層由引擎的方向判定擋，這裡不管。
     * 清單順序就是選單順序；引擎退回版面時取「第一個不需要疊層的」，所以直式把 `center` 放第一。
     */
    private val LANDSCAPE = listOf(
        LayoutTemplate(FULL, LiveOrientation.LANDSCAPE, needsOverlays = false),
        LayoutTemplate(PIP, LiveOrientation.LANDSCAPE, needsOverlays = true),
        LayoutTemplate(SIDE, LiveOrientation.LANDSCAPE, needsOverlays = true),
    )

    private val PORTRAIT = listOf(
        LayoutTemplate(CENTER, LiveOrientation.PORTRAIT, needsOverlays = false),
        LayoutTemplate(STACK, LiveOrientation.PORTRAIT, needsOverlays = true),
        LayoutTemplate(FULLCROP, LiveOrientation.PORTRAIT, needsOverlays = false),
    )

    fun templates(orientation: LiveOrientation): List<LayoutTemplate> = when (orientation) {
        LiveOrientation.LANDSCAPE -> LANDSCAPE
        LiveOrientation.PORTRAIT -> PORTRAIT
    }

    /**
     * 把設定裡的代號換成 [orientation] 這個方向實際要用的版面。
     *
     * 另一個方向的代號照「長得最像」對過來：side ⇄ stack（都有側欄格子）、
     * pip ⇄ center（遊戲為主＋小窗）、full → center、fullcrop → pip。
     * 不認得的代號退回該方向第一個不需要疊層的版面。
     */
    fun resolve(layoutId: String, orientation: LiveOrientation): String = when (orientation) {
        LiveOrientation.LANDSCAPE -> when (layoutId) {
            FULL, PIP, SIDE -> layoutId
            STACK -> SIDE
            CENTER, FULLCROP -> PIP
            else -> FULL
        }
        LiveOrientation.PORTRAIT -> when (layoutId) {
            STACK, CENTER, FULLCROP -> layoutId
            SIDE -> STACK
            FULL, PIP -> CENTER
            else -> CENTER
        }
    }

    /**
     * 這個版面有沒有放鏡頭的位置。`full` 沒有：使用者開了鏡頭卻選 `full`，鏡頭不會出現在畫面上，
     * 引擎可以用這個判斷要不要真的開鏡頭（省電、省熱），畫面也可以提示改選 `pip`。
     */
    fun hasCameraSlot(layoutId: String, orientation: LiveOrientation): Boolean =
        resolve(layoutId, orientation) != FULL
}
