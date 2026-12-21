package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative

/** 原生層錯誤碼（ChiakiErrorCode）成功值。 */
const val ERROR_SUCCESS: Int = 0

/**
 * ChiakiErrorCode 裡呼叫端需要**辨認**的那幾個值。
 *
 * 序數來自 `chiaki-ng/lib/include/chiaki/common.h` 的 enum 宣告順序（`SUCCESS = 0` 起逐一遞增），
 * 上游沒有為這個 enum 提供對外的數值常數，JNI 又是以 `jint` 透傳，所以只能在這裡對照一份。
 * 只列真的要分支判斷的幾個：全抄一份沒人維護，而抄錯的代價是「取消被當成一般失敗」
 * （10 §1.2：取消時 `attempt()` 會把 `CANCELLED` 覆蓋成 `PUNCH_FAILED` 並多記一筆埋點）。
 */
object ChiakiErrors {
    /** 網路層失敗；跟「token 被拒」要分開，否則斷網會被講成登入過期（10 §1.4）。 */
    const val NETWORK: Int = 6

    /**
     * 主機沒有回應：`chiaki_holepunch_session_start` 等主機加入逾時時回的是這個，
     * 不是 [TIMEOUT]（holepunch.c:1103-1106 把 TIMEOUT 換成 HOST_DOWN）。
     */
    const val HOST_DOWN: Int = 8

    /** 打不通：`check_candidates` 等不到任何候選位址的回應（holepunch.c 的 "Waiting for candidate responses timed out"）。 */
    const val HOST_UNREACH: Int = 9

    /** 參數不合法，例如 consoleUid 長度不對。 */
    const val INVALID_DATA: Int = 11

    /** 使用者取消（`chiaki_holepunch_main_thread_cancel` 打斷了阻塞呼叫）。 */
    const val CANCELED: Int = 14

    const val TIMEOUT: Int = 15

    /** 會話指標無效——JNI 在拿到 0 指標時回這個，不假造更具體的錯誤碼。 */
    const val UNINITIALIZED: Int = 18

    /** HTTP 非 200。在 PSN 路徑上等同「token 不被接受」，呼叫端引導重新登入（10 §1.4）。 */
    const val HTTP_NONOK: Int = 21

    /**
     * **不是** ChiakiErrorCode，是 Kotlin 端自己的：PSN 推播 WebSocket 一直沒開起來，
     * `chiaki_holepunch_session_create` 卡在等 WS_OPEN（holepunch.c:918），被 [HolepunchSession] 的
     * 看門狗放棄。值刻意取得很大，與上游 enum（目前到 21）不會撞；它不會被送進原生層，
     * 所以 [ChiakiException.of] 不能拿它查 `errorCodeToString`。
     */
    const val PSN_PUSH_STUCK: Int = 0x7E57_0001
}

/**
 * 原生層回報的錯誤。[errorCode] 為 ChiakiErrorCode。
 *
 * 訊息取自原生層，屬於技術字串，不直接顯示給使用者；UI 需自行對應本地化文案。
 */
class ChiakiException(
    val errorCode: Int,
    message: String,
) : Exception(message) {
    companion object {
        internal fun of(errorCode: Int): ChiakiException =
            ChiakiException(errorCode, runCatching { ChiakiNative.errorCodeToString(errorCode) }.getOrElse { "error $errorCode" })
    }
}

/**
 * 是不是「使用者按了取消」而不是「真的失敗」。
 *
 * 遠端連線頁的 catch 靠這個把 `CANCELLED` 與 `PUNCH_FAILED` 分開（10 §1.2 契約表）：
 * 取消不記失敗埋點、不顯示失敗文案。
 */
val ChiakiException.isCanceled: Boolean get() = errorCode == ChiakiErrors.CANCELED

/** 逾時；失敗歸因要靠它把「主機沒回應」與「打洞打不通」分開（10 §2 P1-6）。 */
val ChiakiException.isTimeout: Boolean get() = errorCode == ChiakiErrors.TIMEOUT

/** 配對失敗（含使用者取消以外的所有失敗）。 */
class PairingException(message: String) : Exception(message)
