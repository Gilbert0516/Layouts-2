package com.dylan.remotepad.about

/**
 * 第三方元件清單（02 §2.1）。內容與根目錄 NOTICE 同步；改 NOTICE 時同步改這裡。
 *
 * 名稱、授權代號、版本與網址都是識別字，不進 strings.xml、不翻譯（04 §5.1）。
 */
data class ThirdPartyComponent(
    val name: String,
    val license: String,
    /** 版本號或 commit 前綴。 */
    val version: String,
    val url: String,
)

object ThirdPartyNotices {

    /** 進到 APK 裡的原生層與資產。 */
    val Components: List<ThirdPartyComponent> = listOf(
        ThirdPartyComponent(
            name = "chiaki-ng",
            license = "AGPL-3.0 (with OpenSSL exception)",
            version = "6547d8ae",
            url = "https://github.com/streetpea/chiaki-ng",
        ),
        ThirdPartyComponent(
            name = "OpenSSL",
            license = "Apache-2.0",
            version = "3.5.8",
            url = "https://github.com/openssl/openssl",
        ),
        ThirdPartyComponent(
            name = "Opus",
            license = "BSD-3-Clause",
            version = "1.5.2",
            url = "https://opus-codec.org",
        ),
        ThirdPartyComponent(
            name = "miniupnpc",
            license = "BSD-3-Clause",
            version = "2.2.8",
            url = "https://github.com/miniupnp/miniupnp",
        ),
        ThirdPartyComponent(
            name = "json-c",
            license = "MIT",
            version = "0.17-20230812",
            url = "https://github.com/json-c/json-c",
        ),
        ThirdPartyComponent(
            name = "nanopb",
            license = "Zlib",
            version = "0.4.9.1",
            url = "https://github.com/nanopb/nanopb",
        ),
        ThirdPartyComponent(
            name = "Jerasure",
            license = "BSD-3-Clause",
            version = "505ccb4b",
            url = "https://github.com/streetpea/jerasure",
        ),
        ThirdPartyComponent(
            name = "gf-complete",
            license = "BSD-3-Clause",
            version = "fa54a467",
            url = "https://github.com/streetpea/gf-complete",
        ),
        ThirdPartyComponent(
            name = "curl",
            license = "curl",
            version = "8.11.0",
            url = "https://github.com/curl/curl",
        ),
        ThirdPartyComponent(
            name = "Oboe",
            license = "Apache-2.0",
            version = "1.9.3",
            url = "https://github.com/google/oboe",
        ),
        // AI 副駕駛（docs/23）：NOTICE 從引入時就列了，這裡當時漏了，2026-11-16 補齊
        ThirdPartyComponent(
            name = "openai-kotlin",
            license = "MIT",
            version = "4.1.0",
            url = "https://github.com/aallam/openai-kotlin",
        ),
        ThirdPartyComponent(
            name = "Ktor",
            license = "Apache-2.0",
            version = "3.0.0",
            url = "https://github.com/ktorio/ktor",
        ),
        // 直播助手（docs/28）：平台 API 與聊天室、鏡頭小窗
        ThirdPartyComponent(
            name = "OkHttp",
            license = "Apache-2.0",
            version = "4.12.0",
            url = "https://github.com/square/okhttp",
        ),
        ThirdPartyComponent(
            name = "CameraX",
            license = "Apache-2.0",
            version = "1.4.2",
            url = "https://developer.android.com/jetpack/androidx/releases/camera",
        ),
    )

    /** 打包在 core-ui 的字型（05 §12）。 */
    val Fonts: List<ThirdPartyComponent> = listOf(
        ThirdPartyComponent(
            name = "Chakra Petch",
            license = "OFL-1.1",
            version = "Cadson Demak",
            url = "https://github.com/cadsondemak/chakra-petch",
        ),
        ThirdPartyComponent(
            name = "Barlow",
            license = "OFL-1.1",
            version = "Jeremy Tribby",
            url = "https://github.com/jpt/barlow",
        ),
        ThirdPartyComponent(
            name = "Saira, Saira Condensed",
            license = "OFL-1.1",
            version = "Omnibus-Type",
            url = "https://github.com/Omnibus-Type/Saira",
        ),
    )

    /** 以 Gradle 座標引用、不隨原始碼倉庫的閉源 SDK（02 §2.1）。 */
    val ClosedSourceSdks: List<ThirdPartyComponent> = listOf(
        ThirdPartyComponent(
            name = "Firebase Analytics, Remote Config",
            license = "Google Firebase terms",
            version = "com.google.firebase",
            url = "https://firebase.google.com/terms",
        ),
        ThirdPartyComponent(
            name = "Google Play Billing Library",
            license = "Google Play Billing terms",
            version = "com.android.billingclient:billing",
            url = "https://developer.android.com/google/play/billing",
        ),
        // 直播助手的 YouTube 登入（docs/28 §6.2）
        ThirdPartyComponent(
            name = "Google Play services Auth",
            license = "Google APIs Terms of Service",
            version = "com.google.android.gms:play-services-auth",
            url = "https://developers.google.com/terms",
        ),
    )

    /** 授權頁顯示的完整清單。 */
    val All: List<ThirdPartyComponent> = Components + Fonts + ClosedSourceSdks
}
