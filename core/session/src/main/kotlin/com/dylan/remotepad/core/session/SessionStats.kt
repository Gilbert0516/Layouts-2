package com.dylan.remotepad.core.session

/**
 * 一次會話統計取樣（02 §4 的效能疊層）。
 *
 * [packetsReceived] 與 [packetsLost] 是**區間值**而不是累計值：原生端讀完就重置，
 * 所以「每秒的遺失數」才有意義——累計值在畫面上永遠只會慢慢增加，看不出現在很糟。
 */
data class SessionStats(
    /** 來回時間；libchiaki 從回饋通道量到的，串流剛開始時可能還是 0。 */
    val rttMs: Int,
    /** 實測位元率（kbps）；由主機回饋估算，不是我們要的檔位。 */
    val bitrateKbps: Int,
    val packetsReceived: Long,
    val packetsLost: Long,
) {
    /** 這個區間的封包遺失率（0..1）；沒有收到任何封包時是 0，不是 100%。 */
    val packetLossRatio: Double
        get() {
            val total = packetsReceived + packetsLost
            return if (total <= 0) 0.0 else packetsLost.toDouble() / total
        }

    companion object {
        val Empty: SessionStats = SessionStats(rttMs = 0, bitrateKbps = 0, packetsReceived = 0, packetsLost = 0)
    }
}
