package com.dylan.remotepad.core.session

import android.content.Context
import android.content.pm.PackageManager

/**
 * 裝置形態（docs/11 D1）。
 *
 * 放在 core-session 而不是 app：Android TV 的付費點是會話層的硬約束（06 §9），
 * [RemoteSession] 要知道自己跑在哪一種形態上，不能只靠 UI 藏入口。
 */
enum class FormFactor {
    PHONE,
    TV,
    ;

    companion object {
        /**
         * 以 `FEATURE_LEANBACK` 判斷。與 app 的 `MainActivity` 切導航圖用同一個判準，
         * 兩邊才不會出現「顯示 TV 頁、會話卻當成手機」的錯位。
         */
        fun of(context: Context): FormFactor =
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) TV else PHONE
    }
}
