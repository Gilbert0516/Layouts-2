package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 虛擬手柄的顯示偏好（01 §4.2）；控制器頁與串流頁共用同一份。
 *
 * 三態而不是開關：接上實體手柄後有人要它讓開、有人要兩套同時用（觸控板、陀螺儀、
 * MIC 這些鍵實體手柄上沒有），[AUTO] 只是預設，不該是唯一行為。
 */
interface InputPreferences {
    val padVisibility: Flow<PadVisibility>

    /** 虛擬手柄透明度，範圍見 [MIN_PAD_ALPHA] 與 [MAX_PAD_ALPHA]。 */
    val padAlpha: Flow<Float>

    suspend fun setPadVisibility(value: PadVisibility)

    suspend fun setPadAlpha(value: Float)

    /**
     * 接上實體手柄時的「要不要同時顯示虛擬手柄」提示是不是已經問過。
     *
     * [PadVisibility.AUTO] 的預設行為是「有實體手柄就把虛擬手柄藏起來」，使用者看到的
     * 是二選一，回報就是「還是不能和實體手柄並存」。問一次就夠，之後尊重使用者的選擇（一-1）。
     */
    val padCoexistHintSeen: Flow<Boolean>

    suspend fun setPadCoexistHintSeen(value: Boolean)

    /**
     * 按鍵背後的遮罩濃度（0 = 不畫），範圍見 [MIN_PAD_SCRIM] 與 [MAX_PAD_SCRIM]。
     *
     * [padAlpha] 只能讓按鍵本身更淡或更實，上限 1.0 也提不高它與亮色遊戲畫面的對比；
     * 回饋 四-6 要的是「可調透明度的遮罩」，那是墊在按鍵與畫面之間的另一層。
     */
    val padScrim: Flow<Float>

    suspend fun setPadScrim(value: Float)

    /**
     * 串流頁的手柄佈局檔位（15 §2.5）；**null 代表使用者從沒選過**。
     *
     * 分得出「沒選過」與「選了標準」是這條偏好的重點：串流頁的預設從標準改成精簡，
     * 只能套在沒表態的人身上，已經選過標準的人再被換回精簡就是把設定吃掉。
     */
    val streamPadPreset: Flow<StreamPadPreset?>

    suspend fun setStreamPadPreset(value: StreamPadPreset)

    /**
     * 串流頁檔位為自訂時使用的佈局 id（19 B2a）；null 代表沒選過。
     *
     * 指向的佈局可能已被刪除，讀的一方要自己退回預設檔位。
     */
    val streamCustomLayoutId: Flow<String?>

    suspend fun setStreamCustomLayoutId(value: String)

    /**
     * 手柄模式的按鍵震動等級，範圍見 [MIN_BUTTON_HAPTIC_STRENGTH] 與 [MAX_BUTTON_HAPTIC_STRENGTH]（19 A5）。
     */
    val buttonHapticStrength: Flow<Int>

    suspend fun setButtonHapticStrength(value: Int)

    companion object {
        const val MIN_BUTTON_HAPTIC_STRENGTH: Int = 0
        const val MAX_BUTTON_HAPTIC_STRENGTH: Int = 3
        const val DEFAULT_BUTTON_HAPTIC_STRENGTH: Int = 1

        const val MIN_PAD_ALPHA: Float = 0.3f
        const val MAX_PAD_ALPHA: Float = 1.0f
        const val DEFAULT_PAD_ALPHA: Float = 0.7f

        const val MIN_PAD_SCRIM: Float = 0f

        /** 上限刻意不到全黑：遮罩是為了讓按鍵看得清楚，不是把遊戲蓋掉。 */
        const val MAX_PAD_SCRIM: Float = 0.6f

        /** 預設 0：沒要求過的人不該突然發現畫面變暗。 */
        const val DEFAULT_PAD_SCRIM: Float = 0f
    }
}

@Singleton
class InputPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : InputPreferences {

    override val padVisibility: Flow<PadVisibility> = store.data
        .map {
            PreferenceCodec.decode(
                it[PreferenceKeys.INPUT_PAD_VISIBILITY],
                PadVisibility.entries.toTypedArray(),
                PadVisibility.AUTO,
            )
        }
        .distinctUntilChanged()

    override val padCoexistHintSeen: Flow<Boolean> = store.data
        .map { it[PreferenceKeys.INPUT_PAD_COEXIST_HINT_SEEN] ?: false }
        .distinctUntilChanged()

    override val padScrim: Flow<Float> = store.data
        .map {
            (it[PreferenceKeys.INPUT_PAD_SCRIM] ?: InputPreferences.DEFAULT_PAD_SCRIM)
                .coerceIn(InputPreferences.MIN_PAD_SCRIM, InputPreferences.MAX_PAD_SCRIM)
        }
        .distinctUntilChanged()

    override val padAlpha: Flow<Float> = store.data
        .map {
            (it[PreferenceKeys.INPUT_PAD_ALPHA] ?: InputPreferences.DEFAULT_PAD_ALPHA)
                .coerceIn(InputPreferences.MIN_PAD_ALPHA, InputPreferences.MAX_PAD_ALPHA)
        }
        .distinctUntilChanged()

    override suspend fun setPadVisibility(value: PadVisibility) {
        store.edit { it[PreferenceKeys.INPUT_PAD_VISIBILITY] = PreferenceCodec.encode(value) }
    }

    override suspend fun setPadCoexistHintSeen(value: Boolean) {
        store.edit { it[PreferenceKeys.INPUT_PAD_COEXIST_HINT_SEEN] = value }
    }

    override suspend fun setPadScrim(value: Float) {
        val clamped = value.coerceIn(InputPreferences.MIN_PAD_SCRIM, InputPreferences.MAX_PAD_SCRIM)
        store.edit { it[PreferenceKeys.INPUT_PAD_SCRIM] = clamped }
    }

    override suspend fun setPadAlpha(value: Float) {
        val clamped = value.coerceIn(InputPreferences.MIN_PAD_ALPHA, InputPreferences.MAX_PAD_ALPHA)
        store.edit { it[PreferenceKeys.INPUT_PAD_ALPHA] = clamped }
    }

    // 這一條不能用 PreferenceCodec.decode 的「找不到就回預設」：那會把「沒選過」
    // 和「選了某一檔」混成同一件事，而串流頁的新預設正好只能套在沒選過的人身上
    override val streamPadPreset: Flow<StreamPadPreset?> = store.data
        .map { prefs ->
            prefs[PreferenceKeys.INPUT_STREAM_PAD_PRESET]
                ?.let { raw -> StreamPadPreset.entries.firstOrNull { it.storageKey == raw } }
        }
        .distinctUntilChanged()

    override suspend fun setStreamPadPreset(value: StreamPadPreset) {
        store.edit { it[PreferenceKeys.INPUT_STREAM_PAD_PRESET] = PreferenceCodec.encode(value) }
    }

    override val streamCustomLayoutId: Flow<String?> = store.data
        .map { it[PreferenceKeys.INPUT_STREAM_CUSTOM_LAYOUT_ID] }
        .distinctUntilChanged()

    override suspend fun setStreamCustomLayoutId(value: String) {
        store.edit { it[PreferenceKeys.INPUT_STREAM_CUSTOM_LAYOUT_ID] = value }
    }

    override val buttonHapticStrength: Flow<Int> = store.data
        .map {
            (it[PreferenceKeys.INPUT_BUTTON_HAPTIC_STRENGTH] ?: InputPreferences.DEFAULT_BUTTON_HAPTIC_STRENGTH)
                .coerceIn(InputPreferences.MIN_BUTTON_HAPTIC_STRENGTH, InputPreferences.MAX_BUTTON_HAPTIC_STRENGTH)
        }
        .distinctUntilChanged()

    override suspend fun setButtonHapticStrength(value: Int) {
        val clamped = value.coerceIn(
            InputPreferences.MIN_BUTTON_HAPTIC_STRENGTH,
            InputPreferences.MAX_BUTTON_HAPTIC_STRENGTH,
        )
        store.edit { it[PreferenceKeys.INPUT_BUTTON_HAPTIC_STRENGTH] = clamped }
    }
}
