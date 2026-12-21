package com.dylan.remotepad.feature.live.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * 用到才要的權限（docs/28 §7.9：CAMERA 第一次開鏡頭時才要，RECORD_AUDIO 第一次開麥克風進直播時才要）。
 *
 * [request] 已經有權限就直接跑 onGranted；沒有就跳系統對話框，同意後才跑。
 * 拒絕了 [denied] 變 true，畫面顯示一句說明與「打開設定」，其他功能照常（docs/28 §13 第 6 條）。
 */
class PermissionGate internal constructor(
    private val launch: (onGranted: () -> Unit) -> Unit,
    val denied: Boolean,
) {
    fun request(onGranted: () -> Unit) = launch(onGranted)
}

@Composable
internal fun rememberPermissionGate(permission: String): PermissionGate {
    val context = LocalContext.current
    var denied by rememberSaveable(permission) { mutableStateOf(false) }
    val pending = remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending.value
        pending.value = null
        if (granted) {
            denied = false
            action?.invoke()
        } else {
            denied = true
        }
    }
    // 使用者從系統設定打開權限回來時，說明要自己消失（重組時重新查一次）
    val nowGranted = context.hasPermission(permission)
    return PermissionGate(
        launch = { onGranted ->
            if (context.hasPermission(permission)) {
                onGranted()
            } else {
                pending.value = onGranted
                runCatching { launcher.launch(permission) }.onFailure { denied = true }
            }
        },
        denied = denied && !nowGranted,
    )
}

internal fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
