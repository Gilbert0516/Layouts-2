package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.session.ProFeature

/**
 * 使用者設定過權益之後的樣子（docs/28 §9.2）。
 *
 * 純函式：`settings` 永遠是使用者想要的原樣（買了 Pro 之後原樣回來，§9.2「已經擺好的鏡頭與版面
 * 設定保留著」），這裡只產出「現在觀眾看到什麼」，不回寫。
 *
 * 畫質不收費（2026-11-16 起）：檔位與手調碼率原樣通過，這裡不碰；裝置與平台的上限由 [QualityPlanner] 管。
 */
internal object EffectiveSettings {

    /** 版面退回時的首選代號。 */
    const val FALLBACK_LAYOUT = "full"

    data class Result(
        val settings: LiveSettings,
        /** 關浮水印在收費又沒買：浮水印一定要畫，使用者關不掉（試用場也一樣）。 */
        val watermarkForced: Boolean,
    )

    /**
     * @param allows 權益判定（`LiveEntitlements.allows`）
     * @param layouts 某個方向有哪些版面（`LayoutCatalog.templates`）；回空清單表示目錄還不知道，
     *   這時不動 layoutId，交給場景那一側自己退回
     */
    fun resolve(
        settings: LiveSettings,
        allows: (ProFeature) -> Boolean,
        layouts: (LiveOrientation) -> List<LayoutTemplate>,
    ): Result {
        var s = settings

        val overlays = allows(ProFeature.LIVE_OVERLAYS)
        if (!overlays) {
            s = s.copy(
                camera = s.camera.copy(enabled = false),
                customLayers = emptyList(),
                chatOverlay = s.chatOverlay.copy(enabled = false),
                alertsEnabled = false,
            )
        }

        val vertical = allows(ProFeature.LIVE_VERTICAL)
        if (!vertical) s = s.copy(orientation = LiveOrientation.LANDSCAPE)

        val simulcast = allows(ProFeature.LIVE_SIMULCAST)
        // 雙格式的第二張畫布是另一個方向，主畫布橫式時它就是直式，所以也要直式權益
        if (!simulcast || !vertical) s = s.copy(dualDestinationId = null)
        if (!simulcast && s.lastDestinationIds.size > 1) {
            s = s.copy(lastDestinationIds = s.lastDestinationIds.take(1))
        }

        if (!allows(ProFeature.LIVE_REPLAY)) s = s.copy(replayBuffer = false)

        s = s.copy(layoutId = resolveLayout(s.layoutId, s.orientation, overlays, layouts))

        val watermarkForced = !allows(ProFeature.LIVE_NO_WATERMARK)
        if (watermarkForced) s = s.copy(watermarkEnabled = true)

        return Result(s, watermarkForced)
    }

    /**
     * 版面要符合方向，而且沒有 [ProFeature.LIVE_OVERLAYS] 時不能用含鏡頭或側欄的版面。
     * 不合就退回 [FALLBACK_LAYOUT]；該方向沒有 `full` 時取第一個不需要疊層的版面。
     */
    private fun resolveLayout(
        layoutId: String,
        orientation: LiveOrientation,
        overlays: Boolean,
        layouts: (LiveOrientation) -> List<LayoutTemplate>,
    ): String {
        val templates = layouts(orientation)
        if (templates.isEmpty()) return layoutId
        val current = templates.firstOrNull { it.id == layoutId }
        if (current != null && (overlays || !current.needsOverlays)) return layoutId
        val usable = templates.filter { overlays || !it.needsOverlays }
        return usable.firstOrNull { it.id == FALLBACK_LAYOUT }?.id
            ?: usable.firstOrNull()?.id
            ?: FALLBACK_LAYOUT
    }
}
