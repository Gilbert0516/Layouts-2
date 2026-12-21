package com.dylan.remotepad.core.session

import android.content.Context
import android.system.Os
import android.util.Log
import com.dylan.remotepad.core.session.jni.ChiakiNative
import java.io.File

/**
 * 給原生層（libcurl + OpenSSL）一個可用的 CA 信任庫。
 *
 * 交叉編譯的 curl 沒有任何內建 CA 路徑（`native/CMakeLists.txt` 的說明），我們把 curl 建成
 * `CURL_CA_FALLBACK`，讓 OpenSSL 用 `X509_STORE_set_default_paths` 讀環境變數：
 * - `SSL_CERT_FILE`：隨 app 附的 Mozilla CA bundle（`assets/cacert.pem`，MPL-2.0），複製到
 *   `filesDir` 後指過去。這是主來源，各家 ROM 都一樣。
 * - `SSL_CERT_DIR`：Android 系統 CA 目錄（14 起在 conscrypt APEX，之前在 /system）。
 *   目錄裡的檔名是 OpenSSL 的 subject hash，`by_dir` 查得到；當 bundle 過期時系統庫能補上。
 *
 * 必須在**任何原生 HTTPS 之前**呼叫——最穩的地方是 `Application.onCreate` 第一行。
 * 環境變數是行程層級的，設一次就好；OpenSSL 在第一次建 SSL_CTX 時才讀。
 */
object NativeTrustStore {

    private const val TAG = "NativeTrustStore"
    private const val ASSET_NAME = "cacert.pem"
    private const val SYSTEM_CA_DIRS = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val file = runCatching { ensureBundle(context.applicationContext) }
            .onFailure { Log.w(TAG, "CA bundle unavailable, native TLS will rely on system dirs only", it) }
            .getOrNull()
        // 主路徑：直接告訴 libcurl CA 檔在哪（CURLOPT_CAINFO，經 rp_curl_shim.h 轉接）。
        // 環境變數在 Android app 行程裡 OpenSSL 不會讀（AT_SECURE → ossl_safe_getenv 回 NULL），
        // 下面的 setenv 只是留給其他可能讀 getenv 的程式庫，不是這條路能通的原因。
        runCatching { ChiakiNative.setCurlCaBundlePath(file?.absolutePath) }
            .onFailure { Log.w(TAG, "setCurlCaBundlePath failed", it) }
        runCatching {
            if (file != null) Os.setenv("SSL_CERT_FILE", file.absolutePath, true)
            Os.setenv("SSL_CERT_DIR", SYSTEM_CA_DIRS, true)
        }.onFailure { Log.w(TAG, "setenv failed", it) }
    }

    /**
     * 把 assets 的 bundle 複製到 filesDir。
     *
     * `.pem` 在 APK 裡會被壓縮，`openFd` 會直接拋 FileNotFoundException（實機踩到），
     * 所以整份讀進記憶體（不到 200 KB）再比對長度：長度不同就重寫——app 升級帶新 bundle
     * 時檔案長度幾乎一定變，比較 hash 對這個用途太重。
     */
    private fun ensureBundle(context: Context): File {
        val target = File(context.filesDir, ASSET_NAME)
        val bytes = context.assets.open(ASSET_NAME).use { it.readBytes() }
        if (target.exists() && target.length() == bytes.size.toLong()) return target
        val tmp = File(context.filesDir, "$ASSET_NAME.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }
}
