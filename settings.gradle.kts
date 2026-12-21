pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// 專案根名稱刻意中性（會出現在公開快照裡）；正式名稱定案後再改。
rootProject.name = "relaypad"

include(":app")
// core-session：唯一直接碰 JNI 的 Kotlin 模組；native/ 的 CMake 由它的 externalNativeBuild 驅動
include(":core:session")
// core-media：MediaCodec 視訊解碼與 SurfaceView 直出
include(":core:media")
// core-ui：兩套主題、共用元件、手柄鍵繪製、邊襯區工具（05）
include(":core:ui")
// core-data：Room、DataStore、Keystore 加密
include(":core:data")
// core-input：虛擬手柄狀態機、實體手柄轉發、感測器、震動
include(":core:input")
// core-net：本地網路檢測（M1）、STUN／UPnP（M2）
include(":core:net")
// core-copilot：AI 副駕駛的服務商 client、提示詞、key 儲存、語音指令映射（docs/23/06 §2.1）；沒有頁面
include(":core:copilot")
include(":core:live")
// feature-*：各頁面；彼此不互相依賴（04 §2.2）
include(":feature:hosts")
include(":feature:controller")
include(":feature:stream")
include(":feature:doctor")
include(":feature:tv")
include(":feature:live")
// corekit：Play Billing、Remote Config、Analytics、ProGate（自 android-pro-iap skill 拷入）
include(":corekit")
// lab-agent：內部演示工具（docs/23/06 §4.1）。目錄在 .gitattributes 標 export-ignore，公開快照沒有它，
// 這條 include 就不執行；公開程式碼裡只留空的掛鉤集合。
if (file("lab/agent").exists()) include(":lab:agent")
