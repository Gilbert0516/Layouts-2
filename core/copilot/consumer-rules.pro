# openai-kotlin + Ktor 3 + OkHttp 的 R8 規則（docs/23/06 §3.3）。
# kotlinx.serialization 的 @Serializable 類別由它自己的 aar 帶 consumer rules，這裡不重複。

# JVM 專用的可選相依，Android 上沒有：slf4j（ktor-client-logging）、管理 API、各種 TLS provider
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn io.ktor.**
-dontwarn kotlinx.io.**

# 引擎在程式碼裡明確傳入（OkHttp.create()），但 Ktor 的 HttpClient() 無參建構仍會掃 ServiceLoader；
# 留著引擎容器類別，避免日後有人用無參建構時在 release 包閃退。
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer { *; }
-keep class io.ktor.client.HttpClientEngineContainer { *; }
